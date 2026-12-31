package com.github.andreyasadchy.xtra.diagnostics

import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import androidx.core.content.edit
import com.github.andreyasadchy.xtra.BuildConfig
import com.github.andreyasadchy.xtra.util.BuildMetadata
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.channels.BufferOverflow
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class DiagnosticsEntryRing(
    private val maxEntries: Int,
) {
    private val entries = ArrayDeque<DiagnosticsEntry>(maxEntries)

    @Synchronized
    fun append(entry: DiagnosticsEntry) {
        if (entries.size == maxEntries) entries.removeFirst()
        entries.addLast(entry)
    }

    @Synchronized
    fun clear() {
        entries.clear()
    }

    @Synchronized
    fun snapshotNewestFirst(): List<DiagnosticsEntry> = entries.toList().asReversed()

    @Synchronized
    fun redactFields(keys: Set<DiagnosticsFieldKey>) {
        if (keys.isEmpty()) return
        val retained = entries.map { entry ->
            entry.copy(fields = entry.fields.filterNot { it.key in keys })
        }
        entries.clear()
        retained.forEach(entries::addLast)
    }
}

internal class DiagnosticsCorrelationIdGenerator {
    private val nextId = AtomicLong()

    fun next(): String = "d${nextId.incrementAndGet().toString().padStart(6, '0')}"
}

internal fun diagnosticsRequestSucceeded(
    httpStatus: Int?,
    graphQlError: Boolean,
    malformedResponse: Boolean,
): Boolean = httpStatus != null && httpStatus in 200..299 && !graphQlError && !malformedResponse

// A 64-bit phone may be running a 32-bit APK.
internal fun processArchitecture(): String {
    val bits = if (Process.is64Bit()) 64 else 32
    val arch = System.getProperty("os.arch")?.takeIf { it.matches(Regex("[A-Za-z0-9_.-]+")) } ?: "unknown"
    val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown"
    return "processBits=$bits processArch=$arch devicePreferredAbi=$abi"
}

class DiagnosticsLogger(
    context: Context,
    private val elapsedRealtime: () -> Long = SystemClock::elapsedRealtime,
    private val wallClock: () -> Long = { System.currentTimeMillis() },
) {
    private val preferences = context.applicationContext.prefs()
    private val entries = DiagnosticsEntryRing(MAX_ENTRIES)
    private val nextSequence = AtomicLong()
    private val nextCorrelationId = DiagnosticsCorrelationIdGenerator()
    private val _changes = MutableSharedFlow<Unit>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    @Volatile
    private var enabled = preferences.getBoolean(C.DIAGNOSTICS_ENABLED, false)

    @Volatile
    private var accountContext: AccountContext? = null

    @Volatile
    private var accountContextEnabled = preferences.getBoolean(
        C.DIAGNOSTICS_ACCOUNT_CONTEXT_ENABLED,
        false,
    )

    val changes: SharedFlow<Unit> = _changes.asSharedFlow()
    val isEnabled: Boolean get() = enabled
    val isAccountContextEnabled: Boolean get() = accountContextEnabled

    fun environment(): DiagnosticsEnvironment = DiagnosticsEnvironment(
        appVersion = BuildConfig.VERSION_NAME,
        appBuild = BuildMetadata.ciBuildNumber.toString(),
        androidApi = Build.VERSION.SDK_INT,
        deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifBlank { "unknown" },
        appearance = com.github.andreyasadchy.xtra.util.DeviceColorDiagnostics.lastApplied,
        process = processArchitecture(),
    )

    fun setEnabled(value: Boolean) {
        enabled = value
        preferences.edit { putBoolean(C.DIAGNOSTICS_ENABLED, value) }
        if (!value) {
            accountContext = null
            clear()
        }
        else _changes.tryEmit(Unit)
    }

    /** Enables raw Twitch account metadata only after an explicit user choice. */
    fun setAccountContextEnabled(value: Boolean) {
        accountContextEnabled = value
        preferences.edit { putBoolean(C.DIAGNOSTICS_ACCOUNT_CONTEXT_ENABLED, value) }
        if (!value) {
            accountContext = null
            synchronized(entries) {
                entries.redactFields(ACCOUNT_CONTEXT_KEYS)
            }
        }
        _changes.tryEmit(Unit)
    }

    /** Updates the in-memory account context; credentials are never accepted here. */
    fun setAccountContext(userId: String?, login: String?) {
        if (!accountContextEnabled) return
        val normalizedUserId = userId?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedLogin = login?.trim()?.takeIf { it.isNotEmpty() }
        if (normalizedUserId == null && normalizedLogin == null) {
            clearAccountContext()
            return
        }
        val next = AccountContext(normalizedUserId, normalizedLogin)
        if (accountContext != next) {
            synchronized(entries) {
                entries.redactFields(ACCOUNT_CONTEXT_KEYS)
            }
        }
        accountContext = next
    }

    fun clearAccountContext() {
        accountContext = null
        synchronized(entries) {
            entries.redactFields(ACCOUNT_CONTEXT_KEYS)
        }
        _changes.tryEmit(Unit)
    }

    fun clear() {
        synchronized(entries) {
            entries.clear()
        }
        _changes.tryEmit(Unit)
    }

    fun snapshot(filter: DiagnosticsFilter = DiagnosticsFilter()): List<DiagnosticsEntry> =
        entries.snapshotNewestFirst().filter(filter::accepts)

    /** Starts a request record without accepting a request object, body, headers, or variables. */
    fun beginRequest(
        category: DiagnosticsCategory,
        transport: DiagnosticsTransport,
        operation: String,
        fields: List<DiagnosticsField> = emptyList(),
    ): RequestToken? {
        if (!enabled) return null
        val token = RequestToken(
            correlationId = nextCorrelationId.next(),
            startedAtElapsedMs = elapsedRealtime(),
            category = category,
            transport = transport,
            operation = operation,
        )
        append(
            category = category,
            severity = DiagnosticsSeverity.DEBUG,
            transport = transport,
            operation = operation,
            event = DiagnosticsLifecycleEvent.REQUEST_STARTED.value,
            phase = DiagnosticsPhase.REQUEST,
            correlationId = token.correlationId,
            fields = fields + DiagnosticsField(DiagnosticsFieldKey.ATTEMPT, "1"),
        )
        return token
    }

    fun finishRequest(
        token: RequestToken?,
        successful: Boolean,
        httpStatus: Int? = null,
        code: String? = null,
        fields: List<DiagnosticsField> = emptyList(),
    ) {
        token ?: return
        if (!token.tryFinish()) return
        append(
            category = token.category,
            severity = if (successful) DiagnosticsSeverity.INFO else DiagnosticsSeverity.WARN,
            transport = token.transport,
            operation = token.operation,
            event = if (successful) {
                DiagnosticsLifecycleEvent.REQUEST_COMPLETED.value
            } else {
                DiagnosticsLifecycleEvent.REQUEST_REJECTED.value
            },
            phase = if (successful) DiagnosticsPhase.RESULT else DiagnosticsPhase.ERROR,
            httpStatus = httpStatus,
            code = code,
            elapsedMs = elapsedRealtime().minus(token.startedAtElapsedMs).coerceAtLeast(0L),
            correlationId = token.correlationId,
            fields = fields + DiagnosticsField(
                DiagnosticsFieldKey.ATTEMPT,
                token.currentAttempt().toString(),
            ),
        )
    }

    fun retryRequest(
        token: RequestToken?,
        fields: List<DiagnosticsField> = emptyList(),
    ) {
        token ?: return
        val attempt = token.nextAttempt()
        event(
            category = token.category,
            severity = DiagnosticsSeverity.WARN,
            transport = token.transport,
            operation = token.operation,
            event = DiagnosticsLifecycleEvent.REQUEST_RETRY.value,
            phase = DiagnosticsPhase.REQUEST,
            correlationId = token.correlationId,
            fields = fields + listOf(
                DiagnosticsField(DiagnosticsFieldKey.ATTEMPT, attempt.toString()),
                DiagnosticsField(DiagnosticsFieldKey.RETRY, "true"),
            ),
        )
    }

    fun failRequest(
        token: RequestToken?,
        code: String,
        fields: List<DiagnosticsField> = emptyList(),
    ) {
        token ?: return
        if (!token.tryFinish()) return
        append(
            category = token.category,
            severity = DiagnosticsSeverity.ERROR,
            transport = token.transport,
            operation = token.operation,
            event = DiagnosticsLifecycleEvent.REQUEST_FAILED.value,
            phase = DiagnosticsPhase.ERROR,
            code = code,
            elapsedMs = elapsedRealtime().minus(token.startedAtElapsedMs).coerceAtLeast(0L),
            correlationId = token.correlationId,
            fields = fields + DiagnosticsField(
                DiagnosticsFieldKey.ATTEMPT,
                token.currentAttempt().toString(),
            ),
        )
    }

    fun newCorrelationId(): String? = nextCorrelationId.next().takeIf { enabled }

    fun event(
        category: DiagnosticsCategory,
        severity: DiagnosticsSeverity = DiagnosticsSeverity.INFO,
        transport: DiagnosticsTransport,
        operation: String,
        event: String,
        phase: DiagnosticsPhase = DiagnosticsPhase.EVENT,
        httpStatus: Int? = null,
        code: String? = null,
        elapsedMs: Long? = null,
        correlationId: String? = null,
        parentCorrelationId: String? = null,
        fields: List<DiagnosticsField> = emptyList(),
    ) {
        if (!enabled) return
        append(
            category = category,
            severity = severity,
            transport = transport,
            operation = operation,
            event = event,
            phase = phase,
            httpStatus = httpStatus,
            code = code,
            elapsedMs = elapsedMs,
            correlationId = correlationId,
            parentCorrelationId = parentCorrelationId,
            fields = fields,
        )
    }

    private fun append(
        category: DiagnosticsCategory,
        severity: DiagnosticsSeverity,
        transport: DiagnosticsTransport,
        operation: String,
        event: String,
        phase: DiagnosticsPhase,
        httpStatus: Int? = null,
        code: String? = null,
        elapsedMs: Long? = null,
        correlationId: String? = null,
        parentCorrelationId: String? = null,
        fields: List<DiagnosticsField> = emptyList(),
    ) {
        if (!enabled) return
        val entry = DiagnosticsSanitizer.entry(
            DiagnosticsEntry(
                sequence = nextSequence.incrementAndGet(),
                timestampMs = wallClock(),
                category = category,
                severity = severity,
                transport = transport,
                operation = operation,
                event = event,
                phase = phase,
                httpStatus = httpStatus,
                code = code,
                elapsedMs = elapsedMs,
                correlationId = correlationId,
                parentCorrelationId = parentCorrelationId,
                fields = fields + accountContextFields(),
            ),
        )
        synchronized(entries) {
            if (!enabled) return
            entries.append(entry)
        }
        _changes.tryEmit(Unit)
    }

    class RequestToken internal constructor(
        val correlationId: String,
        val startedAtElapsedMs: Long,
        val category: DiagnosticsCategory,
        val transport: DiagnosticsTransport,
        val operation: String,
    ) {
        private val terminal = AtomicBoolean(false)
        private val attempt = AtomicLong(1L)

        internal fun tryFinish(): Boolean = terminal.compareAndSet(false, true)

        internal fun nextAttempt(): Long = attempt.incrementAndGet()

        internal fun currentAttempt(): Long = attempt.get()
    }

    companion object {
        const val MAX_ENTRIES = 500

        private val ACCOUNT_CONTEXT_KEYS = setOf(
            DiagnosticsFieldKey.ACCOUNT_ID,
            DiagnosticsFieldKey.ACCOUNT_LOGIN,
        )
    }

    private data class AccountContext(
        val userId: String?,
        val login: String?,
    )

    private fun accountContextFields(): List<DiagnosticsField> {
        if (!accountContextEnabled) return emptyList()
        val context = accountContext ?: return emptyList()
        return buildList {
            context.userId?.let { add(DiagnosticsField(DiagnosticsFieldKey.ACCOUNT_ID, it)) }
            context.login?.let { add(DiagnosticsField(DiagnosticsFieldKey.ACCOUNT_LOGIN, it)) }
        }
    }
}
