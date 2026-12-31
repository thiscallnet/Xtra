package com.github.andreyasadchy.xtra.ui.chat.v2

import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.AnimatedChatWorkload
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.SharedSpriteFrames
import java.nio.ByteBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.text.style.ReplacementSpan
import android.text.style.URLSpan
import android.view.View
import android.view.ViewGroup
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ViewConfiguration
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoader
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetLoadException
import com.github.andreyasadchy.xtra.model.chat.ChatMessage as LegacyChatMessage
import com.github.andreyasadchy.xtra.R
import com.github.andreyasadchy.xtra.ui.chat.MessageClickedChatAdapter
import com.github.andreyasadchy.xtra.ui.chat.forUserCard
import com.github.andreyasadchy.xtra.ui.chat.messageDialogHistory
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatAssetState
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.FrameAtlas
import com.github.andreyasadchy.xtra.ui.chat.v2.assets.ChatImageHandle
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetKey
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensions
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetDimensionsResolver
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatAssetSpec
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatEmoteInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatGifInteraction
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageId
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessage
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatMessageKind
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatSegment
import com.github.andreyasadchy.xtra.ui.chat.v2.domain.ChatUser
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPresentationLabels
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowCompiler
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatPiece
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatEventKind
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatEventPresentation
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatEventVisualStyle
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowBackground
import com.github.andreyasadchy.xtra.ui.chat.v2.presentation.ChatRowUiModel
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatMessageTextView
import com.github.andreyasadchy.xtra.ui.chat.v2.ui.ChatTimelineAdapter
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewRepository
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewState
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreview
import com.github.andreyasadchy.xtra.ui.chat.v2.preview.ChatClipPreviewLink
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatAssetProvider
import com.github.andreyasadchy.xtra.ui.view.CursorAwareMultiAutoCompleteTextView
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.ChatInputEmoteRenderer
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatCatalogEmote
import com.github.andreyasadchy.xtra.ui.chat.v2.recommendations.EmoteRecommendationCatalog
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatNamePaint
import com.github.andreyasadchy.xtra.ui.chat.v2.catalog.ChatEmoteScope
import com.github.andreyasadchy.xtra.ui.chat.chatEdgePaddingDp
import com.github.andreyasadchy.xtra.ui.chat.resolveChatSizing
import com.github.andreyasadchy.xtra.util.IsolatedPreferencesContext
import com.github.andreyasadchy.xtra.util.C
import com.github.andreyasadchy.xtra.util.prefs
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.util.TypedValue
import androidx.test.core.app.ActivityScenario
import com.github.andreyasadchy.xtra.databinding.CombinedChatListItemBinding
import com.github.andreyasadchy.xtra.ui.chat.resolveChatRenderStyle
import com.github.andreyasadchy.xtra.ui.multiview.applyCombinedChatStyle
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.view.doOnPreDraw
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatMessageTextViewTest {
    @Test
    fun userCardPreservesCompiledEmotesAndModerationOffsets() {
        val spec = ChatAssetSpec(ChatAssetKey("card"), 20, 20, 28)
        val row = emoteSpamRow(ChatMessageId("message"), listOf(spec)).copy(moderationPieceRange = 0..1)
        val card = row.forUserCard(LegacyChatMessage(userId = "1"), "1", "login")
        assertTrue(row.pieces.first() is ChatPiece.Username)
        assertEquals(ChatPiece.Text(""), card.pieces.first())
        assertTrue(card.pieces.last() === row.pieces.last())
        assertEquals(row.moderationPieceRange, card.moderationPieceRange)
        assertEquals(Color.TRANSPARENT, card.background)

        val badged = row.copy(pieces = listOf(ChatPiece.Badge(spec)) + row.pieces, moderationPieceRange = 1..2)
        val reply = badged.forUserCard(LegacyChatMessage(userId = "2"), "1", "login")
        assertTrue(badged.pieces.first() is ChatPiece.Badge)
        assertEquals(ChatPiece.Text(""), reply.pieces.first())
        assertTrue(reply.pieces[1] === row.pieces.first())
        assertEquals(badged.moderationPieceRange, reply.moderationPieceRange)
        assertTrue(reply.pieces.last() === row.pieces.last())
    }

    @Test
    fun userCardUsesTransparentImageSurfacesAndThemedButtons() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themes = listOf(
            R.style.DarkTheme, R.style.LightTheme, R.style.AmoledTheme, R.style.BlueTheme,
            R.style.ModernTheme, R.style.ModernAmoledTheme, R.style.ExpressiveDarkTheme,
            R.style.ExpressiveLightTheme, R.style.ExpressiveAmoledTheme, R.style.ExpressiveBlueTheme,
        )
        runOnMain {
            for (theme in themes) {
                val inflater = android.view.LayoutInflater.from(ContextThemeWrapper(context, theme))
                val card = inflater.inflate(R.layout.dialog_chat_message_click, null)
                val badge = inflater.inflate(R.layout.item_user_card_badge, null)
                assertEquals(null, card.findViewById<View>(R.id.userImage).background)
                assertEquals(null, card.findViewById<View>(R.id.badgesRecyclerView).background)
                assertEquals(null, badge.background)
                assertEquals(null, badge.findViewById<View>(R.id.badgeImage).background)
                for (id in listOf(R.id.followButton, R.id.whisperButton, R.id.viewAllBadges, R.id.reply, R.id.copyMessage, R.id.copyClip)) {
                    val button = card.findViewById<com.google.android.material.button.MaterialButton>(id)
                    val surface = com.google.android.material.color.MaterialColors.getColor(
                        button, com.google.android.material.R.attr.colorSurface,
                    )
                    val fill = button.backgroundTintList?.defaultColor ?: Color.TRANSPARENT
                    assertTrue(Color.alpha(button.currentTextColor) > 0)
                    assertNotEquals(if (Color.alpha(fill) == 0) surface else fill, button.currentTextColor)
                }
            }
        }
    }

    @Test
    fun landscapeCardFitsWideBannerWithoutReservingAnEmptyHeader() {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val config = Configuration(base.resources.configuration).apply {
            orientation = Configuration.ORIENTATION_LANDSCAPE
            screenWidthDp = 680
            screenHeightDp = 360
        }
        val context = ContextThemeWrapper(base.createConfigurationContext(config), R.style.ModernTheme)
        runOnMain {
            val card = com.github.andreyasadchy.xtra.databinding.DialogChatMessageClickBinding.inflate(
                android.view.LayoutInflater.from(context),
            )
            val density = context.resources.displayMetrics.density
            fun layout(width: Int) {
                card.root.measure(
                    View.MeasureSpec.makeMeasureSpec((width * density).toInt(), View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec((360 * density).toInt(), View.MeasureSpec.AT_MOST),
                )
                card.root.layout(0, 0, card.root.measuredWidth, card.root.measuredHeight)
            }
            card.userLayout.visibility = View.VISIBLE
            card.userImage.visibility = View.VISIBLE
            card.userName.text = "MASTERSWAGGER"
            card.userName.visibility = View.VISIBLE
            layout(640)
            assertEquals(View.GONE, card.userCover.visibility)
            assertEquals(0, card.identityRow.top - (card.identityRow.parent as View).paddingTop)
            assertTrue(card.contentPane.left >= card.userLayout.right || card.contentPane.right <= card.userLayout.left)
            val banner = Bitmap.createBitmap(1200, 240, Bitmap.Config.ARGB_8888)
            card.userCover.setImageBitmap(banner)
            card.userCover.visibility = View.VISIBLE
            layout(640)
            assertTrue(kotlin.math.abs(card.userCover.width / 5f - card.userCover.height) <= 2f)
            assertTrue(card.identityRow.top >= card.userCover.bottom)
            layout(360)
            assertTrue(card.contentPane.top >= card.userLayout.bottom)
        }
    }

    @Test
    fun userCardHistoryScrollsInsideAnUnboundedSheet() {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.ModernTheme)
        runOnMain {
            val card = android.view.LayoutInflater.from(context).inflate(R.layout.dialog_chat_message_click, null)
            val history = card.findViewById<RecyclerView>(R.id.recyclerView)
            history.layoutManager = LinearLayoutManager(context)
            history.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount() = 50
                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                    object : RecyclerView.ViewHolder(View(parent.context).apply {
                        layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100)
                    }) {}

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
            }
            val width = (320 * context.resources.displayMetrics.density).toInt()
            card.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            card.layout(0, 0, width, card.measuredHeight)
            assertTrue(history.height > 0)
            assertTrue(history.canScrollVertically(1))
            history.scrollBy(0, 200)
            assertTrue(history.canScrollVertically(-1))
        }
    }

    @Test
    fun evictedNoticeStaysVisibleWhenOrdinaryChatArrives() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themed = ContextThemeWrapper(context, com.github.andreyasadchy.xtra.R.style.DarkTheme)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val text = "Verify your phone number to chat."
        val notice = ChatMessage(
            id = ChatMessageId("notice"), channelId = "room", timestampMs = 0,
            user = ChatUser(null, null, null, null), badges = emptyList(),
            segments = emptyList(), kind = ChatMessageKind.NOTICE, systemText = text,
        )
        val selected = LegacyChatMessage(id = notice.id.value, systemMsg = text)
        val compiler = ChatRowCompiler()
        try {
            runOnMain {
                val adapter = MessageClickedChatAdapter(
                    sourceMessages = listOf(selected), selectedMessage = selected,
                    messageTextSize = 14f, animateGifs = false, onReplyClick = {},
                    v2Rows = messageDialogHistory(emptyList(), notice).map { compiler.compile(it) },
                    v2Assets = ChatAssetRepository(scope, ChatAssetLoader { null }),
                    v2EmoteClick = null, v2GifClick = null,
                )
                val holder = adapter.onCreateViewHolder(FrameLayout(themed), 0)
                adapter.onBindViewHolder(holder, 0)
                val selections = mutableListOf<LegacyChatMessage?>()
                adapter.messageClickListener = { current, _ -> selections.add(current) }
                assertTrue(holder.textView.isSelected)
                holder.textView.performClick()
                assertFalse(holder.textView.isSelected)
                assertEquals(null, adapter.selectedMessage)
                val incoming = LegacyChatMessage(type = LegacyChatMessage.USER_MESSAGE, id = "chat", userId = "1")
                adapter.updateV2Messages(listOf(incoming), emptyList())
                assertEquals(1, adapter.itemCount)
                adapter.onBindViewHolder(holder, 0)
                assertTrue(holder.textView.text.contains(text))
                assertFalse(holder.textView.isSelected)
                holder.textView.setBackgroundColor(Color.MAGENTA)
                holder.textView.performClick()
                assertTrue(holder.textView.isSelected)
                holder.textView.performClick()
                assertEquals(Color.MAGENTA, (holder.textView.background as android.graphics.drawable.ColorDrawable).color)
                holder.textView.performClick()
                assertEquals(listOf(null, selected, null, selected), selections)
                adapter.updateV2Messages(listOf(selected), listOf(compiler.compile(notice)))
                assertEquals(1, adapter.itemCount)
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun chatSizeModifierScalesTextEmoteAndBadgeDimensions() {
        IsolatedPreferencesContext(InstrumentationRegistry.getInstrumentation().targetContext).use { context ->
            val prefs = context.prefs()
            prefs.edit()
                .putString(C.CHAT_TEXT_SIZE, "14")
                .putString(C.CHAT_EMOTE_SIZE, "20")
                .putString(C.CHAT_BADGE_SIZE, "10")
                .putInt(C.CHAT_SIZE_MODIFIER, 50)
                .commit()
            val half = resolveChatSizing(context)
            prefs.edit().putInt(C.CHAT_SIZE_MODIFIER, 100).commit()
            val normal = resolveChatSizing(context)
            prefs.edit().putInt(C.CHAT_SIZE_MODIFIER, 200).commit()
            val double = resolveChatSizing(context)

            val density = context.resources.displayMetrics.density
            prefs.edit().putInt(C.CHAT_SIZE_MODIFIER, 100).remove(C.CHAT_EMOTE_SIZE).commit()
            assertEquals((24f * density).roundToInt(), resolveChatSizing(context).emoteHeightPx)
            prefs.edit().putString(C.CHAT_EMOTE_SIZE, "29.5").commit()
            assertEquals((29.5f * density).roundToInt(), resolveChatSizing(context).emoteHeightPx)

            assertTrue(half.textSizeSp < normal.textSizeSp)
            assertTrue(normal.textSizeSp < double.textSizeSp)
            assertTrue(half.emoteHeightPx < normal.emoteHeightPx)
            assertTrue(normal.emoteHeightPx < double.emoteHeightPx)
            assertTrue(half.badgeHeightPx < normal.badgeHeightPx)
            assertTrue(normal.badgeHeightPx < double.badgeHeightPx)
        }
    }

    @Test
    fun eventVisualStylesMatchChatPaddingAndUseUniformTint() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themedContext = ContextThemeWrapper(context, com.github.andreyasadchy.xtra.R.style.DarkTheme)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(themedContext, repository)
        try {
            val density = context.resources.displayMetrics.density
            val initial = listOf(view.paddingStart, view.paddingTop, view.paddingEnd, view.paddingBottom)
            val measurements = runOnMainValue {
                ChatEventVisualStyle.entries.map { style ->
                    view.bind(eventRow(style))
                    listOf(view.paddingStart, view.paddingTop, view.paddingEnd, view.paddingBottom)
                }
            }

            val edge = (chatEdgePaddingDp(context) * density).roundToInt()
            measurements.forEach { measurement ->
                assertEquals(listOf(initial[0] + edge, initial[1], initial[2] + edge, initial[3]), measurement)
            }

            val bitmap = runOnMainResult {
                val width = (200 * density).roundToInt()
                val height = (80 * density).roundToInt()
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                val background = view.background ?: error("Event rows must have a shared background")
                background.setBounds(0, 0, width, height)
                background.draw(Canvas(bitmap))
                bitmap
            }
            val surface = bitmap.getPixel(0, bitmap.height / 2)
            assertNotEquals(0xff101010.toInt(), surface)
            assertEquals(surface, bitmap.getPixel(bitmap.width - 1, bitmap.height / 2))
        } finally {
            view.recycle()
            scope.cancel()
        }
    }

    @Test
    fun eventTintIsUniformInRtl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themedContext = ContextThemeWrapper(context, com.github.andreyasadchy.xtra.R.style.DarkTheme)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(themedContext, repository)
        try {
            val density = context.resources.displayMetrics.density
            val bitmap = runOnMainResult {
                view.layoutDirection = View.LAYOUT_DIRECTION_RTL
                view.bind(eventRow(ChatEventVisualStyle.SUPPORT))
                val background = view.background ?: error("Event rows must have a shared background")
                assertEquals(View.LAYOUT_DIRECTION_RTL, background.layoutDirection)
                val width = (200 * density).roundToInt()
                val height = (80 * density).roundToInt()
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                background.setBounds(0, 0, width, height)
                background.draw(Canvas(bitmap))
                bitmap
            }
            val surface = bitmap.getPixel(0, bitmap.height / 2)
            assertNotEquals(0xff101010.toInt(), surface)
            assertEquals(surface, bitmap.getPixel(bitmap.width - 1, bitmap.height / 2))
        } finally {
            view.recycle()
            scope.cancel()
        }
    }

    @Test
    fun autoModEdgeFollowsLayoutDirectionAndClearsWhenRebound() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        try {
            runOnMain {
                for (locale in listOf("sk", "ar")) {
                    val config = android.content.res.Configuration(context.resources.configuration).apply {
                        setLocale(java.util.Locale.forLanguageTag(locale))
                    }
                    val themed = ContextThemeWrapper(context.createConfigurationContext(config), R.style.DarkTheme)
                    val view = TestTextView(themed, repository)
                    view.layoutDirection = config.layoutDirection
                    view.textSize = 21f
                    val label = themed.getString(R.string.chat_automod_held)
                    val compiler = ChatRowCompiler(labels = ChatPresentationLabels(autoModHeld = label))
                    val notice = ChatMessage(
                        id = ChatMessageId("local"), channelId = "room", timestampMs = 0, user = null,
                        badges = emptyList(), segments = emptyList(), kind = ChatMessageKind.NOTICE,
                        noticeType = "automod_held", systemText = label,
                    )
                    val row = compiler.compile(notice)
                    view.bind(row)
                    val width = (280 * themed.resources.displayMetrics.density).roundToInt()
                    view.measure(
                        View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                    )
                    view.layout(0, 0, width, view.measuredHeight)
                    assertTrue(view.text.contains(label))
                    assertTrue(view.layout.lineCount > 1)
                    assertTrue((0 until view.layout.lineCount).all { view.layout.getEllipsisCount(it) == 0 })
                    val bitmap = Bitmap.createBitmap(width, view.height, Bitmap.Config.ARGB_8888)
                    fun drawBackground() {
                        view.background.setBounds(0, 0, width, view.height)
                        view.background.draw(Canvas(bitmap))
                    }
                    drawBackground()
                    val start = if (locale == "ar") width - 1 else 0
                    val accent = checkNotNull(row.eventPresentation?.leadingEdgeColor)
                    assertEquals(accent, bitmap.getPixel(start, view.height / 2))
                    assertNotEquals(accent, bitmap.getPixel(width - 1 - start, view.height / 2))
                    view.bind(compiler.compile(notice.copy(noticeType = "moderator_action")))
                    drawBackground()
                    assertNotEquals(accent, bitmap.getPixel(start, view.height / 2))
                    view.recycle()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun localizedStreakKeepsPointsTogetherAt320DpWithLargeText() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = android.content.res.Configuration(context.resources.configuration).apply {
            setLocale(java.util.Locale.forLanguageTag("sk"))
        }
        val localized = context.createConfigurationContext(config)
        val themed = ContextThemeWrapper(localized, com.github.andreyasadchy.xtra.R.style.DarkTheme)
        val compiler = ChatRowCompiler(labels = ChatPresentationLabels(
            watchStreakStatus = { user, count ->
                localized.getString(com.github.andreyasadchy.xtra.R.string.chat_watch_streak_status, user, count)
            },
        ))
        val name = "VeryLongViewerName123456"
        val row = compiler.compile(ChatMessage(
            id = ChatMessageId("streak"), channelId = "room", timestampMs = 0,
            user = ChatUser("42", name.lowercase(), name, null), badges = emptyList(),
            segments = listOf(ChatSegment.Text("GG team")), kind = ChatMessageKind.NOTICE,
            noticeType = "watch_streak", watchStreakCount = 7, watchStreakPoints = 700,
        ))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            runOnMain {
                val view = TestTextView(themed, ChatAssetRepository(scope, ChatAssetLoader { null }))
                val width = (320 * themed.resources.displayMetrics.density).roundToInt()
                view.layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
                view.textSize = 14f * 1.25f
                view.bind(row)
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                view.layout(0, 0, width, view.measuredHeight)
                val text = view.text.toString()
                assertTrue(text.contains(name))
                assertTrue(text.contains("séria 7 streamov"))
                val points = text.indexOf("+700")
                assertTrue(points >= 2)
                val layout = view.layout
                val line = layout.getLineForOffset(points)
                assertEquals(line, layout.getLineForOffset(points - 2))
                assertEquals(line + 1, layout.getLineForOffset(text.indexOf("GG team")))
                assertTrue((0 until layout.lineCount).all { layout.getEllipsisCount(it) == 0 })
                view.recycle()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun longEventTitlesWrapInsideTheSharedTextView() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val themedContext = ContextThemeWrapper(context, com.github.andreyasadchy.xtra.R.style.DarkTheme)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(themedContext, repository)
        try {
            runOnMain {
                val width = (240 * context.resources.displayMetrics.density).roundToInt()
                view.layoutParams = ViewGroup.LayoutParams(width, ViewGroup.LayoutParams.WRAP_CONTENT)
                view.bind(eventRow(ChatEventVisualStyle.SUPPORT, "A very long actor and event title that must wrap across multiple lines"))
                view.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                view.layout(0, 0, width, view.measuredHeight)
                assertTrue(view.layout.lineCount > 1)
            }
        } finally {
            view.recycle()
            scope.cancel()
        }
    }

    @Test
    fun pendingAssetsKeepFallbacksAndRowGeometry() {
        pendingEmoteShowsTextFallbackWithoutChangingFinalGeometry()
        inlineObjectCarriersKeepWrappedEmotesVisible()
        failedBadgeNeverDrawsItsName()
        emoteFallbackIsVisibleWhilePendingAndAfterFailure()
        rowRemainsVisibleWhileInitialAssetsSettle()
    }

    private fun pendingEmoteShowsTextFallbackWithoutChangingFinalGeometry() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val asset = CompletableDeferred<ChatImageHandle?>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { asset.await() })
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("missing"), 20, 20, 28)
        lateinit var span: ReplacementSpan
        try {
            runOnMain {
                view.bind(row(spec, username = "login", fallback = "OMEGALUL"))
                val spanned = view.text as Spanned
                val usernameColor = spanned.getSpans(0, 5, ForegroundColorSpan::class.java).single().foregroundColor
                assertNotEquals(Color.WHITE, usernameColor)
                assertEquals(1f, view.alpha)
                assertTrue(view.text.toString().contains("login"))
                span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                val metrics = Paint.FontMetricsInt()
                assertEquals(spec.compositionWidth, span.getSize(Paint(), spanned, 0, 1, metrics))
                assertTrue(metrics.descent - metrics.ascent >= spec.compositionHeight)
                assertTrue(hasVisiblePixels(draw(span, spanned, metrics)))
            }
            asset.complete(ChatImageHandle { SolidDrawable(Color.RED) })
            withTimeout(2_000) {
                while (repository.peek(spec.key) !is ChatAssetState.Ready) delay(1)
            }
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                val metrics = Paint.FontMetricsInt()
                assertEquals(1f, view.alpha)
                assertEquals(spec.compositionWidth, span.getSize(Paint(), spanned, 0, 1, metrics))
                assertTrue(containsColor(draw(span, spanned, metrics), Color.RED))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun sameMessageRebindWaitsForVisualAssets() {
        sameIdRebindShowsPreviewWhileAnimationIsPending()
        sameIdRebindStagesPendingEmoteSpamUntilAllAssetsAreReady()
        sameIdRebindStagesComposedOverlayUntilTheOverlayIsReady()
        stagedRowAppliesTextFallbackAfterTerminalAssetFailure()
    }

    @Test
    fun combinedChatReappliesStyleToTheSameMessage() {
        ActivityScenario.launch(ChatMessageTextViewTestActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val binding = CombinedChatListItemBinding.inflate(activity.layoutInflater, activity.root, false)
                val view = binding.messageText
                val metrics = activity.resources.displayMetrics
                val row = textRow("A message in multiview")
                val defaults = resolveChatRenderStyle(activity)
                val animation = ChatMessageTextView::class.java.getDeclaredField("animateGifs").apply { isAccessible = true }
                for (style in listOf(
                    defaults.copy(textSizeSp = 24f, emoteHeightPx = 78, edgePaddingDp = 12, animateGifs = false),
                    defaults.copy(textSizeSp = 12f, emoteHeightPx = 42, edgePaddingDp = 0, animateGifs = true),
                )) {
                    view.applyCombinedChatStyle(style)
                    view.bind(row)
                    assertEquals(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, style.textSizeSp, metrics), view.textSize, 0.01f)
                    assertEquals(style.emoteHeightPx, view.timelineLineHeightPx)
                    assertEquals((style.edgePaddingDp * metrics.density).roundToInt(), view.paddingStart)
                    assertEquals(style.animateGifs, animation.getBoolean(view))
                }
            }
        }
    }

    @Test
    fun sharedPendingEmoteCommitsNewestSameIdRowWithoutReloading() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val asset = CompletableDeferred<ChatImageHandle?>()
        val loads = AtomicInteger()
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            loads.incrementAndGet()
            asset.await()
        })
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("shared-pending"), 16, 16, 24)
        try {
            runOnMain { view.bind(row(spec, username = "original")) }
            awaitAssetRequested(repository, spec.key)
            awaitPreDraw(view)
            runOnMain {
                view.bind(row(spec, username = "intermediate"))
                view.bind(row(spec, username = "latest"))
                assertTrue(view.text.toString().contains("original"))
                assertEquals(1, repository.observerCount(spec.key))
            }
            asset.complete(ChatImageHandle { SolidDrawable(Color.BLUE) })
            awaitSettled(repository, listOf(spec.key))
            repeat(3) { awaitPreDraw(view) }
            runOnMain {
                assertEquals(1, loads.get())
                assertEquals(1, repository.observerCount(spec.key))
                assertTrue(view.text.toString(), view.text.toString().contains("latest"))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun sameIdRebindShowsPreviewWhileAnimationIsPending() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val animation = CompletableDeferred<ChatImageHandle?>()
        val preview = ChatAssetKey("preview")
        val spec = ChatAssetSpec(ChatAssetKey("animation"), 16, 16, 24, previewKey = preview)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            if (key == preview) ChatImageHandle { SolidDrawable(Color.RED) } else animation.await()
        })
        val attached = attachView(repository)
        val view = attached.view
        val candidate = row(spec)
        try {
            runOnMain {
                view.bind(textRow("unresolved", candidate.id))
                view.bind(candidate)
            }
            fun assertRendered(key: ChatAssetKey, color: Int) {
                awaitSettled(repository, listOf(key))
                awaitPreDraw(view)
                runOnMain {
                    val text = view.text as Spanned
                    val span = text.getSpans(0, text.length, ReplacementSpan::class.java).single()
                    assertTrue(containsColor(draw(span, text, Paint.FontMetricsInt()), color))
                }
            }
            assertRendered(preview, Color.RED)
            animation.complete(ChatImageHandle { SolidDrawable(Color.BLUE) })
            assertRendered(spec.key, Color.BLUE)
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun sameIdRebindStagesPendingEmoteSpamUntilAllAssetsAreReady() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releases = (0 until 24).associate { index ->
            "spam-$index" to CompletableDeferred<ChatImageHandle?>()
        }
        val repository = ChatAssetRepository(
            scope = scope,
            loader = ChatAssetLoader { key ->
                releases[key.value]?.await() ?: ChatImageHandle { SolidDrawable(Color.RED) }
            },
            // This test controls each deferred independently. Let every candidate reach the
            // loader so the partial-release assertions do not depend on semaphore acquisition
            // order in the bounded production repository.
            maxConcurrentLoads = releases.size,
        )
        val attached = attachView(repository)
        val view = attached.view
        val oldSpec = ChatAssetSpec(ChatAssetKey("old-emote"), 16, 16, 24)
        val candidateSpecs = releases.keys.map { key ->
            ChatAssetSpec(ChatAssetKey(key), 16, 16, 24)
        }
        val oldRow = emoteSpamRow(ChatMessageId("spam-row"), listOf(oldSpec))
        val candidateRow = emoteSpamRow(ChatMessageId("spam-row"), candidateSpecs)
        try {
            runOnMain {
                // Rows are inset by the chat edge padding; keep the same 160px of text width.
                val edgePx = (chatEdgePaddingDp(context) * context.resources.displayMetrics.density).roundToInt()
                view.layoutParams = FrameLayout.LayoutParams(160 + 2 * edgePx, ViewGroup.LayoutParams.WRAP_CONTENT)
                view.bind(oldRow)
            }
            awaitSettled(repository, listOf(oldSpec.key))
            awaitPreDraw(view)
            val initial = runOnMainValue {
                val spanned = view.text as Spanned
                Triple(view.text.toString(), view.layout.lineCount, spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).size)
            }

            runOnMain { view.bind(candidateRow) }
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                assertEquals(1f, view.alpha)
                assertEquals(initial.first, view.text.toString())
                assertEquals(initial.second, view.layout.lineCount)
                assertEquals(initial.third, spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).size)
            }

            candidateSpecs.take(12).forEach { spec ->
                releases.getValue(spec.key.value).complete(ChatImageHandle { SolidDrawable(Color.BLUE) })
            }
            awaitSettled(repository, candidateSpecs.take(12).map(ChatAssetSpec::key))
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                assertEquals(initial.first, view.text.toString())
                assertEquals(initial.third, spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).size)
            }

            candidateSpecs.drop(12).forEach { spec ->
                releases.getValue(spec.key.value).complete(ChatImageHandle { SolidDrawable(Color.BLUE) })
            }
            awaitSettled(repository, candidateSpecs.map(ChatAssetSpec::key))
            awaitPreDraw(view)
            val final = runOnMainValue {
                val spanned = view.text as Spanned
                val spans = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java)
                Triple(
                    view.layout.lineCount,
                    spans.size,
                    spans.all { hasVisiblePixels(draw(it, spanned, Paint.FontMetricsInt())) },
                )
            }
            assertEquals(candidateSpecs.size, final.second)
            assertTrue(final.first in 2..8)
            assertTrue(final.third)
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun inlineObjectCarriersKeepWrappedEmotesVisible() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val drawCount = AtomicInteger()
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { CountingDrawable(drawCount) }
        })
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("inline-object-emote"), 20, 20, 28)
        val normalRow = ChatRowUiModel(
            id = ChatMessageId("inline-object-normal"),
            channelId = "channel",
            timestampText = null,
            pieces = buildList {
                add(ChatPiece.Username("viewer", 0xffff8a80.toInt()))
                add(ChatPiece.Text(" AGREED."))
                repeat(8) { index ->
                    add(ChatPiece.Text(" "))
                    add(ChatPiece.Emote(spec, "EMOTE_$index", animated = false))
                }
            },
            background = 0xff101010.toInt(),
            accessibilityText = "viewer AGREED. 8 emotes",
            reply = null,
            source = null,
            isAction = false,
        )
        val event = ChatEventPresentation(
            kind = ChatEventKind.SUBSCRIPTION,
            visualStyle = ChatEventVisualStyle.SUPPORT,
            icon = ChatPiece.Text("★"),
            titlePieces = listOf(ChatPiece.Text("Viewer subscribed", bold = true)),
            bodyPieces = buildList {
                add(ChatPiece.Username("0__x", 0xffff8a80.toInt()))
                add(ChatPiece.Text("biden:"))
                repeat(27) { index ->
                    add(ChatPiece.Text(" "))
                    add(ChatPiece.Emote(spec, "DUMPER_$index", animated = false))
                }
            },
            accessibilityText = "Viewer subscribed with 27 emotes",
        )
        val eventRow = ChatRowUiModel(
            id = ChatMessageId("inline-object-event"),
            channelId = "channel",
            timestampText = null,
            pieces = event.flatten(),
            background = 0xff101010.toInt(),
            backgroundStyle = ChatRowBackground.EVENT,
            eventPresentation = event,
            accessibilityText = event.accessibilityText,
            reply = null,
            source = null,
            isAction = false,
        )
        try {
            runOnMain { view.bind(normalRow) }
            awaitSettled(repository, listOf(spec.key))
            awaitPreDraw(view)
            val normalWide = runOnMainValue { drawView(view, 600, drawCount) }
            val normalNarrow = runOnMainValue { drawView(view, 150, drawCount) }
            assertEquals(8, normalWide.draws)
            assertEquals(8, normalNarrow.draws)
            assertTrue(normalNarrow.lines > normalWide.lines)

            runOnMain { view.bind(eventRow) }
            awaitPreDraw(view)
            val eventWide = runOnMainValue { drawView(view, 600, drawCount) }
            val eventNarrow = runOnMainValue { drawView(view, 180, drawCount) }
            assertEquals(27, eventWide.draws)
            assertEquals(27, eventNarrow.draws)
            assertTrue(eventNarrow.lines > eventWide.lines)
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun stagedRowsRespectLifecycleAndNewerBinds() {
        stagedRowSurvivesDetachAndReattachUntilItsAssetCompletes()
        newerSameIdBindDiscardsAnObsoleteStagedRow()
        sameKeyRebindKeepsTheExistingAssetLoad()
        recycledRowRemainsVisibleWithPendingAssets()
    }

    private fun stagedRowSurvivesDetachAndReattachUntilItsAssetCompletes() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releaseCandidate = CompletableDeferred<ChatImageHandle?>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            when (key.value) {
                "visible-staged" -> ChatImageHandle { SolidDrawable(Color.RED) }
                "pending-staged" -> releaseCandidate.await()
                else -> null
            }
        })
        val attached = attachView(repository)
        val view = attached.view
        val id = ChatMessageId("detach-reattach-staged")
        val visibleSpec = ChatAssetSpec(ChatAssetKey("visible-staged"), 16, 16, 24)
        val pendingSpec = ChatAssetSpec(ChatAssetKey("pending-staged"), 16, 16, 24)
        try {
            runOnMain { view.bind(row(visibleSpec, fallback = "VISIBLE", animated = false).copy(id = id)) }
            awaitSettled(repository, listOf(visibleSpec.key))
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertTrue(containsColor(draw(span, spanned, Paint.FontMetricsInt()), Color.RED))
            }

            runOnMain {
                view.bind(row(pendingSpec, fallback = "STAGED", animated = false).copy(id = id))
                view.detachedForTest()
                view.attachedForTest()
            }
            awaitAssetRequested(repository, pendingSpec.key)

            releaseCandidate.complete(ChatImageHandle { SolidDrawable(Color.BLUE) })
            withTimeout(2_000) {
                while (repository.peek(pendingSpec.key) !is ChatAssetState.Ready) delay(1)
            }
            awaitPreDraw(view)

            runOnMain {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertTrue(containsColor(draw(span, spanned, Paint.FontMetricsInt()), Color.BLUE))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun retriesAndEvictionRespectTheVisibleComposition() {
        readyEmoteRecoversAfterItsDrawableIsEvicted()
        retryableFailureKeepsRowVisibleUntilRecovery()
        revealedRowDoesNotChangeDuringALaterRetry()
        failedCompositeLatchesOnlyItsComposition()
        failedNamePaintDoesNotChangeWhenItsImageRecovers()
    }

    private fun readyEmoteRecoversAfterItsDrawableIsEvicted() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val attempts = AtomicInteger()
        val key = ChatAssetKey("evicted-emote")
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            if (attempts.incrementAndGet() == 1) {
                ChatImageHandle { null }
            } else {
                ChatImageHandle { SolidDrawable(Color.GREEN) }
            }
        })
        val attached = attachView(repository)
        try {
            val spec = ChatAssetSpec(key, 16, 16, 24)
            runOnMain { attached.view.bind(row(spec, animated = false)) }
            awaitSettled(repository, listOf(key))

            // The first READY handle cannot create a drawable, matching a decoded image that
            // was evicted from Coil's cache before the TextView drew it. Drawing the span must
            // trigger a reload rather than leave the emote permanently represented by a space.
            runOnMain {
                val spanned = attached.view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                draw(span, spanned, Paint.FontMetricsInt())
            }
            awaitSettled(repository, listOf(key))
            awaitPreDraw(attached.view)

            val bitmap = runOnMainResult {
                val spanned = attached.view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                draw(span, spanned, Paint.FontMetricsInt())
            }
            assertTrue(containsColor(bitmap, Color.GREEN))
            assertEquals(2, attempts.get())
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun sameIdRebindStagesComposedOverlayUntilTheOverlayIsReady() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val overlayRelease = CompletableDeferred<ChatImageHandle?>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            when (key.value) {
                "old-composed" -> ChatImageHandle { SolidDrawable(Color.RED) }
                "composed-base" -> ChatImageHandle { SolidDrawable(Color.BLUE) }
                "composed-overlay" -> overlayRelease.await()
                else -> null
            }
        })
        val attached = attachView(repository)
        val view = attached.view
        val oldSpec = ChatAssetSpec(ChatAssetKey("old-composed"), 16, 16, 24)
        val composite = ChatAssetSpec(
            key = ChatAssetKey("composed-base"),
            sourceWidth = 16,
            sourceHeight = 16,
            targetHeight = 24,
            overlays = listOf(
                ChatAssetSpec(ChatAssetKey("composed-overlay"), sourceWidth = 0, sourceHeight = 1, targetHeight = 24),
            ),
        )
        try {
            runOnMain {
                view.layoutParams = FrameLayout.LayoutParams(160, ViewGroup.LayoutParams.WRAP_CONTENT)
                view.bind(emoteSpamRow(ChatMessageId("composite-row"), listOf(oldSpec)))
            }
            awaitSettled(repository, listOf(oldSpec.key))
            awaitPreDraw(view)
            val oldText = runOnMainValue { view.text.toString() }

            runOnMain { view.bind(emoteSpamRow(ChatMessageId("composite-row"), listOf(composite))) }
            awaitSettled(repository, listOf(composite.key))
            awaitPreDraw(view)
            runOnMain {
                assertEquals(oldText, view.text.toString())
                assertEquals(1, (view.text as Spanned).getSpans(0, view.text.length, ReplacementSpan::class.java).size)
            }
            overlayRelease.complete(ChatImageHandle { SolidDrawable(Color.GREEN) })
            awaitSettled(repository, composite.allKeysForTest())
            awaitRenderedComposition(view)
            runOnMain {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                val bitmap = draw(span, spanned, Paint.FontMetricsInt())
                assertFalse(containsColor(bitmap, Color.BLUE))
                assertTrue(containsColor(bitmap, Color.GREEN))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun newerSameIdBindDiscardsAnObsoleteStagedRow() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releases = (1..2).associate { index ->
            "obsolete-$index" to CompletableDeferred<ChatImageHandle?>()
        }
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            when (key.value) {
                "visible-a" -> ChatImageHandle { SolidDrawable(Color.RED) }
                else -> releases[key.value]?.await()
            }
        })
        val attached = attachView(repository)
        val view = attached.view
        val aSpec = ChatAssetSpec(ChatAssetKey("visible-a"), 16, 16, 24)
        val bSpecs = releases.keys.map { key -> ChatAssetSpec(ChatAssetKey(key), 16, 16, 24) }
        val id = ChatMessageId("superseded-row")
        try {
            runOnMain {
                view.bind(emoteSpamRow(id, listOf(aSpec)))
            }
            awaitSettled(repository, listOf(aSpec.key))
            awaitPreDraw(view)
            val aText = runOnMainValue { view.text.toString() }

            runOnMain { view.bind(emoteSpamRow(id, bSpecs)) }
            bSpecs.forEach { awaitAssetRequested(repository, it.key) }
            awaitPreDraw(view)
            runOnMain { view.bind(emoteSpamRow(id, listOf(aSpec))) }
            runOnMain {
                assertEquals(aText, view.text.toString())
                assertEquals(1, (view.text as Spanned).getSpans(0, view.text.length, ReplacementSpan::class.java).size)
                bSpecs.forEach { assertEquals(0, repository.observerCount(it.key)) }
            }

            bSpecs.forEach { releases.getValue(it.key.value).complete(ChatImageHandle { SolidDrawable(Color.BLUE) }) }
            delay(100)
            awaitPreDraw(view)
            runOnMain {
                assertEquals(aText, view.text.toString())
                assertEquals(1, (view.text as Spanned).getSpans(0, view.text.length, ReplacementSpan::class.java).size)
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun stagedRowAppliesTextFallbackAfterTerminalAssetFailure() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            when (key.value) {
                "visible-before-failure" -> ChatImageHandle { SolidDrawable(Color.RED) }
                "terminal-emote" -> throw ChatAssetLoadException(404)
                else -> null
            }
        })
        val attached = attachView(repository)
        val view = attached.view
        val id = ChatMessageId("terminal-staged-row")
        val visibleSpec = ChatAssetSpec(ChatAssetKey("visible-before-failure"), 16, 16, 24)
        val failedSpec = ChatAssetSpec(ChatAssetKey("terminal-emote"), 20, 20, 28)
        try {
            runOnMain { view.bind(emoteSpamRow(id, listOf(visibleSpec))) }
            awaitSettled(repository, listOf(visibleSpec.key))
            awaitPreDraw(view)

            runOnMain {
                view.bind(emoteSpamRow(id, listOf(failedSpec)))
            }
            awaitPresentationTerminal(repository, listOf(failedSpec.key))
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertEquals(1f, view.alpha)
                assertTrue(span.getSize(Paint(), spanned, 0, 1, Paint.FontMetricsInt()) >= failedSpec.compositionWidth)
                assertTrue(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun failedBadgeNeverDrawsItsName() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { throw ChatAssetLoadException(404) })
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("badge"), 18, 18, 18)
        try {
            runOnMain { view.bind(badgeRow(spec, "subscriber")) }
            awaitPresentationTerminal(repository, listOf(spec.key))
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertEquals(1f, view.alpha)
                assertEquals(spec.compositionWidth, span.getSize(Paint(), spanned, 0, 1, Paint.FontMetricsInt()))
                assertFalse(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun emoteFallbackIsVisibleWhilePendingAndAfterFailure() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releaseFailure = CompletableDeferred<Unit>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            releaseFailure.await()
            throw ChatAssetLoadException(404)
        })
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("failed-emote"), 20, 20, 28)
        lateinit var span: ReplacementSpan
        try {
            runOnMain {
                view.bind(row(spec, fallback = "OMEGALUL"))
                val spanned = view.text as Spanned
                span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertEquals(1f, view.alpha)
                assertTrue(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }

            releaseFailure.complete(Unit)
            awaitPresentationTerminal(repository, listOf(spec.key))
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                assertEquals(1f, view.alpha)
                assertTrue(span.getSize(Paint(), spanned, 0, 1, Paint.FontMetricsInt()) >= spec.compositionWidth)
                assertTrue(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun rowRemainsVisibleWhileInitialAssetsSettle() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = CompletableDeferred<ChatImageHandle?>()
        val second = CompletableDeferred<ChatImageHandle?>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            when (key.value) {
                "first" -> first.await()
                "second" -> {
                    second.await()
                    throw ChatAssetLoadException(404)
                }
                else -> null
            }
        })
        val attached = attachView(repository)
        val view = attached.view
        val firstSpec = ChatAssetSpec(ChatAssetKey("first"), 20, 20, 28)
        val secondSpec = ChatAssetSpec(ChatAssetKey("second"), 20, 20, 28)
        val row = ChatRowUiModel(
            id = ChatMessageId("two-assets"),
            channelId = "channel",
            timestampText = null,
            pieces = listOf(
                ChatPiece.Emote(firstSpec, "FIRST"),
                ChatPiece.Emote(secondSpec, "SECOND"),
            ),
            background = 0xff101010.toInt(),
            accessibilityText = "two assets",
            reply = null,
            source = null,
            isAction = false,
        )
        try {
            runOnMain {
                view.bind(row)
                assertEquals(1f, view.alpha)
            }

            first.complete(ChatImageHandle { SolidDrawable(Color.RED) })
            awaitSettled(repository, listOf(firstSpec.key))
            awaitPreDraw(view)
            runOnMain { assertEquals(1f, view.alpha) }

            second.complete(null)
            awaitPresentationTerminal(repository, listOf(secondSpec.key))
            awaitPreDraw(view)
            runOnMain { assertEquals(1f, view.alpha) }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun retryableFailureKeepsRowVisibleUntilRecovery() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val firstFailed = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val secondRelease = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val repository = ChatAssetRepository(
            scope = scope,
            loader = ChatAssetLoader {
                if (attempts.incrementAndGet() == 1) {
                    firstFailed.complete(Unit)
                    null
                } else {
                    secondStarted.complete(Unit)
                    secondRelease.await()
                    ChatImageHandle { SolidDrawable(Color.RED) }
                }
            },
        )
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("retryable"), 20, 20, 28)
        try {
            runOnMain { view.bind(row(spec, fallback = "OMEGALUL")) }
            firstFailed.await()
            withTimeout(2_000) {
                while (repository.peek(spec.key) !is ChatAssetState.Failed) delay(1)
            }
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertEquals(1f, view.alpha)
                assertTrue(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }

            withTimeout(3_000) { secondStarted.await() }
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertEquals(1f, view.alpha)
                assertTrue(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }

            secondRelease.complete(Unit)
            withTimeout(2_000) {
                while (repository.peek(spec.key) !is ChatAssetState.Ready) delay(1)
            }
            awaitPreDraw(view)
            runOnMain { assertEquals(1f, view.alpha) }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun sameKeyRebindKeepsTheExistingAssetLoad() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val release = CompletableDeferred<ChatImageHandle?>()
        val loads = AtomicInteger()
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            loads.incrementAndGet()
            release.await()
        })
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("same-key"), 20, 20, 28)
        try {
            val row = row(spec)
            runOnMain {
                view.bind(row)
                assertEquals(1, repository.observerCount(spec.key))
                view.bind(row)
                assertEquals(1, repository.observerCount(spec.key))
            }
            withTimeout(2_000) { while (loads.get() < 1) delay(1) }
            assertEquals(1, loads.get())
            release.complete(ChatImageHandle { SolidDrawable(Color.RED) })
            withTimeout(2_000) {
                while (repository.peek(spec.key) !is ChatAssetState.Ready) delay(1)
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun revealedRowDoesNotChangeDuringALaterRetry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retryStarted = CompletableDeferred<Unit>()
        val retryRelease = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            if (attempts.incrementAndGet() == 1) throw ChatAssetLoadException(404)
            retryStarted.complete(Unit)
            retryRelease.await()
            ChatImageHandle { SolidDrawable(Color.RED) }
        })
        val attached = attachView(repository)
        val view = attached.view
        val spec = ChatAssetSpec(ChatAssetKey("latched"), 20, 20, 28)
        try {
            runOnMain { view.bind(row(spec, fallback = "OMEGALUL")) }
            awaitPresentationTerminal(repository, listOf(spec.key))
            awaitPreDraw(view)
            runOnMain {
                assertEquals(1f, view.alpha)
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertTrue(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }

            repository.invalidate(setOf(spec.key))
            retryStarted.await()
            awaitPreDraw(view)
            runOnMain {
                assertEquals(1f, view.alpha)
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                assertTrue(hasVisiblePixels(draw(span, spanned, Paint.FontMetricsInt())))
            }

            retryRelease.complete(Unit)
            withTimeout(2_000) {
                while (repository.peek(spec.key) !is ChatAssetState.Ready) delay(1)
            }
            awaitPreDraw(view)
            runOnMain { assertEquals(1f, view.alpha) }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun recycledRowRemainsVisibleWithPendingAssets() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val backlog = CompletableDeferred<ChatImageHandle?>()
        val second = CompletableDeferred<ChatImageHandle?>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            when (key.value) {
                "second-row" -> second.await()
                "pending-99" -> kotlinx.coroutines.awaitCancellation()
                else -> backlog.await()
            }
        })
        val attached = attachView(repository)
        val view = attached.view
        try {
            val secondSpec = ChatAssetSpec(ChatAssetKey("second-row"), 20, 20, 28)
            runOnMain {
                repeat(100) { index ->
                    val spec = ChatAssetSpec(ChatAssetKey("pending-$index"), 20, 20, 28)
                    view.bind(row(spec, username = "login"))
                    assertEquals(1f, view.alpha)
                    assertTrue(view.text.toString().contains("login"))
                    view.recycle()
                }
                view.bind(row(secondSpec))
                assertEquals(1f, view.alpha)
            }
            // Free the loader slots from the burst, leaving the last recycled row pending.
            backlog.complete(ChatImageHandle { SolidDrawable(Color.BLUE) })
            second.complete(ChatImageHandle { SolidDrawable(Color.RED) })
            withTimeout(2_000) {
                while (repository.peek(secondSpec.key) !is ChatAssetState.Ready) delay(1)
            }
            awaitPreDraw(view)
            runOnMain { assertEquals(1f, view.alpha) }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun clipPreviewsReserveSpaceAndHandleFailedLoads() {
        clipRowReservesGeometryWhileMetadataAndThumbnailLoad()
        failedClipMetadataDoesNotGrowLaterOnSameBinding()
        failedClipThumbnailDoesNotChangeWhenItsImageRecovers()
    }

    private fun clipRowReservesGeometryWhileMetadataAndThumbnailLoad() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val releaseMetadata = CompletableDeferred<ChatClipPreview?>()
        val releaseThumbnail = CompletableDeferred<ChatImageHandle?>()
        val clipRepository = ChatClipPreviewRepository(scope) { releaseMetadata.await() }
        val assetRepository = ChatAssetRepository(scope, ChatAssetLoader { releaseThumbnail.await() })
        val attached = attachView(assetRepository, clipRepository)
        val view = attached.view
        val link = ChatClipPreviewLink("clip-slug", "https://clips.twitch.tv/clip-slug")
        val row = ChatRowUiModel(
            id = ChatMessageId("clip-row"),
            channelId = "channel",
            timestampText = null,
            pieces = listOf(ChatPiece.Text(link.url)),
            background = 0xff101010.toInt(),
            accessibilityText = link.url,
            reply = null,
            source = null,
            isAction = false,
            clipPreviews = listOf(link),
        )
        try {
            runOnMain {
                view.bind(row)
                assertEquals(1f, view.alpha)
            }
            awaitPreDraw(view)
            val reservedHeight = view.measuredHeight
            releaseMetadata.complete(ChatClipPreview(
                title = "clip",
                broadcasterName = "broadcaster",
                creatorName = "creator",
                thumbnailUrl = "thumbnail",
                gameName = "game",
                durationSeconds = 30,
                createdAt = null,
            ))
            withTimeout(2_000) {
                while (assetRepository.peek(ChatAssetKey("thumbnail")) is ChatAssetState.Missing) delay(1)
            }
            awaitPreDraw(view)
            runOnMain {
                assertEquals(1f, view.alpha)
                assertEquals(reservedHeight, view.measuredHeight)
            }
            releaseThumbnail.complete(ChatImageHandle { SolidDrawable(Color.RED) })
            withTimeout(2_000) {
                while (assetRepository.peek(ChatAssetKey("thumbnail")) !is ChatAssetState.Ready) delay(1)
            }
            awaitPreDraw(view)
            runOnMain {
                assertEquals(1f, view.alpha)
                assertEquals(reservedHeight, view.measuredHeight)
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun failedCompositeLatchesOnlyItsComposition() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            if (key.value == "A") ChatImageHandle { SolidDrawable(Color.RED) }
            else throw ChatAssetLoadException(404)
        })
        val attached = attachView(repository)
        val view = attached.view
        val plain = ChatAssetSpec(ChatAssetKey("A"), 20, 20, 28)
        val composite = plain.copy(
            overlays = listOf(ChatAssetSpec(ChatAssetKey("B"), 20, 20, 28)),
        )
        val row = ChatRowUiModel(
            id = ChatMessageId("composite-latch"),
            channelId = "channel",
            timestampText = null,
            pieces = listOf(
                ChatPiece.Emote(plain, "A"),
                ChatPiece.Emote(composite, "A+B"),
            ),
            background = 0xff101010.toInt(),
            accessibilityText = "A A+B",
            reply = null,
            source = null,
            isAction = false,
        )
        try {
            runOnMain { view.bind(row) }
            awaitPresentationTerminal(repository, listOf(plain.key, composite.overlays.single().key))
            awaitPreDraw(view)
            runOnMain {
                val spanned = view.text as Spanned
                val spans = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java)
                    .sortedBy { spanned.getSpanStart(it) }
                assertEquals(2, spans.size)
                assertTrue(containsColor(draw(spans[0], spanned, Paint.FontMetricsInt()), Color.RED))
                assertTrue(hasVisiblePixels(draw(spans[1], spanned, Paint.FontMetricsInt())))
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun failedNamePaintDoesNotChangeWhenItsImageRecovers() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val retryStarted = CompletableDeferred<Unit>()
        val retryRelease = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val key = ChatAssetKey("paint")
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            if (attempts.incrementAndGet() == 1) throw ChatAssetLoadException(404)
            retryStarted.complete(Unit)
            retryRelease.await()
            ChatImageHandle { SolidDrawable(Color.RED) }
        })
        val attached = attachView(repository)
        val view = attached.view
        val row = ChatRowUiModel(
            id = ChatMessageId("paint-latch"),
            channelId = "channel",
            timestampText = null,
            pieces = listOf(
                ChatPiece.Username(
                    value = "painted",
                    color = Color.WHITE,
                    paint = ChatNamePaint(colors = listOf(Color.RED, Color.BLUE), imageUrl = key.value),
                ),
            ),
            background = 0xff101010.toInt(),
            accessibilityText = "painted",
            reply = null,
            source = null,
            isAction = false,
        )
        try {
            runOnMain { view.bind(row) }
            awaitPresentationTerminal(repository, listOf(key))
            awaitPreDraw(view)
            fun nameShader() = runOnMainValue {
                val spanned = view.text as Spanned
                spanned.getSpans(0, 7, CharacterStyle::class.java).mapNotNull { span ->
                    TextPaint().also(span::updateDrawState).shader
                }.first()
            }
            val initialShader = nameShader()
            assertEquals(LinearGradient::class.java, initialShader.javaClass)

            repository.invalidate(setOf(key))
            retryStarted.await()
            awaitPreDraw(view)
            val retryShader = nameShader()
            assertEquals(LinearGradient::class.java, retryShader.javaClass)

            retryRelease.complete(Unit)
            withTimeout(2_000) { while (repository.peek(key) !is ChatAssetState.Ready) delay(1) }
            awaitPreDraw(view)
            val recoveredShader = nameShader()
            assertEquals(LinearGradient::class.java, recoveredShader.javaClass)
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private suspend fun awaitFailedClipLayout(view: View, repository: ChatClipPreviewRepository, slug: String) {
        // The repository publishes before the frame scheduler removes the reserved card.
        // Wait for the view's own layout pass without forcing one from the test.
        withTimeout(2_000) {
            while (repository.peekState(slug) != ChatClipPreviewState.Ready(null) ||
                !runOnMainValue { !view.isLayoutRequested && view.height == view.layoutParams.height && view.alpha == 1f }
            ) delay(16)
        }
    }

    private fun failedClipMetadataDoesNotGrowLaterOnSameBinding() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val loads = AtomicInteger()
        val clipRepository = ChatClipPreviewRepository(
            scope = scope,
            loader = {
                if (loads.incrementAndGet() == 1) null else ChatClipPreview(
                    title = "clip",
                    broadcasterName = "broadcaster",
                    creatorName = "creator",
                    thumbnailUrl = null,
                    gameName = null,
                    durationSeconds = null,
                    createdAt = null,
                )
            },
            negativeTtlMs = 0,
        )
        val assetRepository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val attached = attachView(assetRepository, clipRepository)
        val view = attached.view
        val link = ChatClipPreviewLink("retry-clip", "https://clips.twitch.tv/retry-clip")
        try {
            runOnMain { view.bind(textRow(link.url, ChatMessageId("retry-clip-row")).copy(clipPreviews = listOf(link))) }
            awaitFailedClipLayout(view, clipRepository, link.slug)
            val failedHeight = runOnMainValue {
                assertEquals(1f, view.alpha)
                assertEquals(400, view.measuredHeight)
                view.measuredHeight
            }
            runOnMain { view.setRenderingActive(false); view.setRenderingActive(true) }
            withTimeout(2_000) { while (loads.get() < 2) delay(1) }
            awaitPreDraw(view)
            runOnMain {
                assertEquals(1f, view.alpha)
                assertEquals(failedHeight, view.measuredHeight)
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    private fun failedClipThumbnailDoesNotChangeWhenItsImageRecovers() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val clipRepository = ChatClipPreviewRepository(scope) {
            ChatClipPreview(
                title = "clip",
                broadcasterName = "broadcaster",
                creatorName = "creator",
                thumbnailUrl = "thumbnail",
                gameName = null,
                durationSeconds = null,
                createdAt = null,
            )
        }
        val retryStarted = CompletableDeferred<Unit>()
        val retryRelease = CompletableDeferred<Unit>()
        val attempts = AtomicInteger()
        val thumbnailKey = ChatAssetKey("thumbnail")
        val assetRepository = ChatAssetRepository(scope, ChatAssetLoader {
            if (attempts.incrementAndGet() == 1) throw ChatAssetLoadException(404)
            retryStarted.complete(Unit)
            retryRelease.await()
            ChatImageHandle { SolidDrawable(Color.RED) }
        })
        val attached = attachView(assetRepository, clipRepository)
        val view = attached.view
        val link = ChatClipPreviewLink("thumbnail-clip", "https://clips.twitch.tv/thumbnail-clip")
        val row = textRow(link.url, ChatMessageId("thumbnail-clip-row")).copy(clipPreviews = listOf(link))
        fun capture() = runOnMainResult {
            Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
        }
        try {
            runOnMain { view.bind(row) }
            // The repository publishes the 404 before the view's queued frame
            // callback consumes it. Invalidating earlier erases the failed state.
            withTimeout(2_000) {
                while (!runOnMainValue { view.isDirectAssetFailureLatched(thumbnailKey) }) delay(16)
            }
            awaitPreDraw(view)
            val initial = capture()

            assetRepository.invalidate(setOf(thumbnailKey))
            withTimeout(2_000) { retryStarted.await() }
            awaitPreDraw(view)
            assertTrue("Thumbnail changed during retry", initial.sameAs(capture()))

            retryRelease.complete(Unit)
            withTimeout(2_000) { while (assetRepository.peek(thumbnailKey) !is ChatAssetState.Ready) delay(1) }
            awaitPreDraw(view)
            assertTrue("Thumbnail changed on recovery", initial.sameAs(capture()))

            // A different message must actually render the recovered image.
            runOnMain { view.bind(row.copy(id = ChatMessageId("fresh-clip-row"))) }
            awaitPreDraw(view)
            val rebound = capture()
            assertFalse(initial.sameAs(rebound))
            assertTrue(containsColor(rebound, Color.RED))
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun sharedWebpKeepsMovingAfterOwnerIsRecycled() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val bytes = AnimatedChatWorkload.animatedFace(0)
        val shared = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { ChatImageHandle { shared } })
        val spec = ChatAssetSpec(ChatAssetKey("moving"), 56, 56, 56)
        val owner = attachView(repository)
        val peer = attachView(repository)
        // The red face moves vertically. Check pixels instead of relying on isRunning.
        suspend fun awaitMovement(view: ChatMessageTextView) {
            val positions = mutableSetOf<Int>()
            awaitAtlasFrame(view) { pixels ->
                val first = pixels.indexOfFirst { Color.red(it) > 200 && Color.green(it) < 100 && Color.blue(it) < 100 }
                if (first >= 0) positions.add(first / 160)
                positions.size >= 3
            }
        }
        try {
            runOnMain {
                owner.view.layoutParams = FrameLayout.LayoutParams(160, 96)
                peer.view.layoutParams = FrameLayout.LayoutParams(160, 96).apply { topMargin = 100 }
                owner.view.bind(row(spec))
            }
            awaitSettled(repository, listOf(spec.key))
            awaitPreDraw(owner.view)
            awaitMovement(owner.view)
            runOnMain { peer.view.bind(row(spec, id = ChatMessageId("peer"))) }
            awaitPreDraw(peer.view)
            awaitMovement(peer.view)
            runOnMain {
                assertSame(owner.view, shared.callback)
                owner.view.recycle()
                assertSame(peer.view, shared.callback)
            }
            awaitMovement(peer.view)
        } finally {
            owner.close()
            peer.close()
            scope.cancel()
        }
    }

    @Test
    fun standaloneSpriteFramesReuseParentDisplayList() = verifySpriteUpdates(false)

    @Test
    fun sharedFramesUpdateEveryOccurrenceWithoutRedrawingParent() = verifySpriteUpdates(true)

    private fun verifySpriteUpdates(share: Boolean) = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val frames = if (share) SharedSpriteFrames() else null
        val sheet = Bitmap.createBitmap(6, 3, Bitmap.Config.ARGB_8888)
        sheet.eraseColor(Color.RED)
        Canvas(sheet).drawRect(3f, 0f, 6f, 3f, Paint().apply { color = Color.BLUE })
        val atlas = FrameAtlas(sheet, intArrayOf(1, 1, 2, 30_000, 30_000))
        val spec = ChatAssetSpec(ChatAssetKey("standalone"), 1, 1, 32)
        // Distinct drawables on the same sheet. Identical adjacent drawables use a mesh instead.
        val other = if (share) ChatAssetSpec(ChatAssetKey("duplicate"), 1, 1, 32) else spec
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { ChatImageHandle { atlas.newDrawable() } })
        val attached = attachView(repository)
        val view = attached.view
        var parentDraws = 0
        try {
            runOnMain {
                view.sharedSpriteFrames = frames
                val root = view.parent as FrameLayout
                val container = object : FrameLayout(view.context) {
                    override fun dispatchDraw(canvas: Canvas) {
                        parentDraws++
                        super.dispatchDraw(canvas)
                    }
                }
                root.removeView(view)
                root.addView(container)
                container.addView(view)
                view.bind(row(spec).copy(pieces = listOf(
                    ChatPiece.Text("  "), ChatPiece.Emote(spec, "first"),
                    ChatPiece.Text("\n     "), ChatPiece.Emote(other, "second"),
                )))
            }
            awaitSettled(repository, listOf(spec.key, other.key).distinct())
            awaitPreDraw(view)
            var red = emptyList<Int>()
            awaitAtlasFrame(view) { pixels ->
                red = pixels.indices.filter { pixels[it] == Color.RED }
                red.size == 2 * 32 * 32
            }
            runOnMain {
                assertTrue(parentDraws > 0)
                parentDraws = 0
                atlas.tick(atlas.startedAt + 30_000)
                assertFalse(view.isDirty)
            }
            awaitAtlasFrame(view) { pixels -> red.all { pixels[it] == Color.BLUE } }
            runOnMain {
                assertEquals(0, parentDraws)
                if (frames != null) {
                    assertEquals(2, frames.recordings)
                    assertTrue(frames.hits >= 2)
                }
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun replySwipePreservesStandaloneSpriteUpdates() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        val sheet = Bitmap.createBitmap(6, 3, Bitmap.Config.ARGB_8888)
        sheet.eraseColor(Color.RED)
        Canvas(sheet).drawRect(3f, 0f, 6f, 3f, Paint().apply { color = Color.BLUE })
        val atlas = FrameAtlas(sheet, intArrayOf(1, 1, 2, 30_000, 30_000))
        val sprite = atlas.newDrawable()
        val spec = ChatAssetSpec(ChatAssetKey("swipe"), 1, 1, 32)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { ChatImageHandle { sprite } })
        val attached = attachView(repository)
        val view = attached.view
        var replied = false
        fun touch(action: Int, x: Float) {
            val event = MotionEvent.obtain(0, 40, action, x, 20f, 0)
            try {
                assertTrue(view.onTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
        try {
            runOnMain {
                view.layoutDirection = View.LAYOUT_DIRECTION_LTR
                view.swipeReplyAction = { { replied = true } }
                view.bind(row(spec))
            }
            awaitSettled(repository, listOf(spec.key))
            awaitPreDraw(view)
            runOnMain {
                assertTrue(view.isHardwareAccelerated && sprite.isRunning && sprite.layerOnly)
                touch(MotionEvent.ACTION_DOWN, 10f)
                touch(MotionEvent.ACTION_MOVE, 590f)
            }
            awaitPreDraw(view) // Force an inline draw while the reply offset is nonzero.
            // The old node must not consume this update while the sprite is inline.
            runOnMain { atlas.tick(atlas.startedAt + 30_000) }
            awaitAtlasFrame(view) { pixels -> pixels.count { it == Color.BLUE } == 32 * 32 }
            runOnMain { touch(MotionEvent.ACTION_UP, 590f) }
            awaitPreDraw(view)
            runOnMain {
                assertTrue(replied)
                assertTrue(sprite.isRunning && sprite.layerOnly)
                // A node-only update changes pixels without invalidating the text row.
                assertFalse(view.isDirty)
                atlas.tick(atlas.startedAt + 60_000)
                assertFalse(view.isDirty)
            }
            awaitAtlasFrame(view) { pixels -> pixels.count { it == Color.RED } == 32 * 32 }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun sharedAtlasUpdatesBothStandaloneAndOverlaidEmotes() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        // Long frame durations let the test drive a single transition without racing vsync.
        val sheet = Bitmap.createBitmap(6, 3, Bitmap.Config.ARGB_8888)
        sheet.eraseColor(Color.RED)
        Canvas(sheet).drawRect(3f, 0f, 6f, 3f, Paint().apply { color = Color.BLUE })
        val atlas = FrameAtlas(sheet, intArrayOf(1, 1, 2, 30_000, 30_000))
        val plain = ChatAssetSpec(ChatAssetKey("shared"), 1, 1, 32)
        val overlay = ChatAssetSpec(ChatAssetKey("overlay"), 1, 1, 16)
        val composite = plain.copy(overlays = listOf(overlay))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
            ChatImageHandle { if (key == plain.key) atlas.newDrawable() else SolidDrawable(Color.GREEN) }
        })
        val attached = attachView(repository)
        val view = attached.view
        try {
            runOnMain {
                view.bind(row(plain).copy(pieces = listOf(
                    ChatPiece.Emote(plain, "plain"), ChatPiece.Text(" "), ChatPiece.Emote(composite, "mixed"),
                )))
            }
            awaitSettled(repository, listOf(plain.key, overlay.key))
            awaitPreDraw(view)
            suspend fun awaitFrame(color: Int) = awaitAtlasFrame(view) { pixels ->
                pixels.count { it == color } == 2 * 32 * 32 - 16 * 16 &&
                    pixels.count { it == Color.GREEN } == 16 * 16
            }
            awaitFrame(Color.RED)
            // No forced invalidate here. A node-only update would leave the composite red.
            runOnMain { atlas.tick(atlas.startedAt + 30_000) }
            awaitFrame(Color.BLUE)
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun draftMeasurementDoesNotAnimateAndHiddenDraftReleasesSharedImage() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val shared = RecordingAnimatedDrawable()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { ChatImageHandle { shared } })
        val spec = ChatAssetSpec(ChatAssetKey("draft"), 20, 20, 28)
        val attached = attachView(repository)
        val parent = attached.view.parent as FrameLayout
        lateinit var input: CursorAwareMultiAutoCompleteTextView
        lateinit var renderer: ChatInputEmoteRenderer
        try {
            runOnMain {
                input = CursorAwareMultiAutoCompleteTextView(parent.context)
                input.setText("Kappa")
                input.setSelection(2)
                renderer = ChatInputEmoteRenderer(input, repository, true)
                val emote = ChatCatalogEmote(
                    "Kappa", spec, ChatAssetProvider.SEVEN_TV, animated = true,
                )
                renderer.setCatalog(EmoteRecommendationCatalog(listOf(emote)))
                val span = input.text.getSpans(0, 5, ReplacementSpan::class.java).single()
                span.getSize(input.paint, input.text, 0, 5, null)
                assertEquals(0, shared.startCount)
                parent.addView(input, FrameLayout.LayoutParams(400, 160))
            }
            awaitPreDraw(input)
            runOnMain {
                assertTrue(shared.isRunning)
                attached.view.bind(row(spec))
            }
            awaitPreDraw(attached.view)
            runOnMain {
                val text = attached.view.text as Spanned
                val rowSpan = text.getSpans(0, text.length, ReplacementSpan::class.java).single()
                val draftSpan = input.text.getSpans(0, 5, ReplacementSpan::class.java).single()
                val metrics = Paint.FontMetricsInt()
                // Force different bounds regardless of the device's default input font.
                draftSpan.getSize(Paint().apply { textSize = 64f }, input.text, 0, 5, null)
                val before = attached.view.invalidations
                val bounds = shared.boundsChangeCount
                repeat(5) {
                    draw(rowSpan, text, metrics)
                    draw(draftSpan, input.text, metrics)
                }
                assertTrue(shared.boundsChangeCount >= bounds + 9)
                assertEquals(before, attached.view.invalidations)
                shared.invalidateSelf()
                assertTrue(attached.view.invalidations > before)
                input.visibility = View.GONE
                assertSame(attached.view, shared.callback)
                assertTrue(shared.isRunning)
                attached.view.setRenderingActive(false)
                assertTrue(!shared.isRunning)
                input.visibility = View.VISIBLE
            }
            awaitPreDraw(input)
            runOnMain {
                assertTrue(shared.isRunning)
                assertEquals("Kappa", input.text.toString())
                assertEquals(2, input.selectionStart)
                input.text.clear()
                renderer.render()
                assertTrue(!shared.isRunning)
            }
        } finally {
            runOnMain {
                renderer.dispose()
                parent.removeView(input)
            }
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun evictedAnimationStaysStoppedWhileReloadIsPending() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val animated = RecordingAnimatedDrawable()
        var loads = 0
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            if (++loads > 1) kotlinx.coroutines.awaitCancellation()
            object : ChatImageHandle {
                override fun newDrawable() = animated
                override fun evictWhenUnobserved() = true
            }
        })
        val attached = attachView(repository)
        try {
            runOnMain { attached.view.bind(row(ChatAssetSpec(ChatAssetKey("eviction"), 20, 20, 28))) }
            awaitPreDraw(attached.view)
            runOnMain {
                assertTrue(animated.isRunning)
                attached.view.setRenderingActive(false)
                attached.view.setRenderingActive(true)
                assertTrue(!animated.isRunning)
                assertEquals(null, animated.callback)
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun parentVisibilityPausesAndResumesAnimatedEmotes() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var animated: RecordingAnimatedDrawable
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { RecordingAnimatedDrawable().also { animated = it } }
        })
        val attached = attachView(repository)
        try {
            runOnMain {
                attached.view.bind(row(ChatAssetSpec(ChatAssetKey("visibility-animation"), 20, 20, 28)))
            }
            awaitPreDraw(attached.view)
            runOnMain {
                assertTrue(animated.isRunning)
                val parent = attached.view.parent as View
                parent.visibility = View.GONE
                assertTrue(!animated.isRunning)
                assertEquals(null, animated.callback)
                parent.visibility = View.VISIBLE
                assertTrue(animated.isRunning)
                attached.view.setRenderingActive(false)
                parent.visibility = View.GONE
                parent.visibility = View.VISIBLE
                assertTrue(!animated.isRunning)
                attached.view.setRenderingActive(true)
                assertTrue(animated.isRunning)
            }
        } finally {
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun drawRepeatedEmoteRow() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var animated: RecordingAnimatedDrawable
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { RecordingAnimatedDrawable().also { animated = it } }
        })
        val view = TestTextView(context, repository)
        val spec = ChatAssetSpec(ChatAssetKey("repeated-animation"), 20, 20, 28)
        try {
            runOnMain {
                view.layoutParams = android.view.ViewGroup.LayoutParams(600, android.view.ViewGroup.LayoutParams.WRAP_CONTENT)
                view.bind(emoteSpamRow(ChatMessageId("spam"), List(16) { spec }))
                layoutForTouch(view)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                repeat(7) { run ->
                    val elapsed = kotlin.system.measureNanoTime { repeat(100) { view.draw(canvas) } }
                    android.util.Log.i("RenderWork", "chat run=$run ns=$elapsed")
                }
                assertEquals(1, animated.boundsChangeCount)
                val before = animated.runningChecks
                view.draw(canvas)
                assertEquals(1, animated.runningChecks - before)
                view.recycle()
                bitmap.recycle()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun interleavedEmotesCheckAnimationOncePerDrawablePerDraw() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val created = mutableListOf<RecordingAnimatedDrawable>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { RecordingAnimatedDrawable().also { created.add(it) } }
        })
        val first = ChatAssetSpec(ChatAssetKey("first"), 20, 20, 28)
        val second = first.copy(key = ChatAssetKey("second"))
        try {
            runOnMain {
                val view = TestTextView(context, repository)
                view.layoutParams = ViewGroup.LayoutParams(600, ViewGroup.LayoutParams.WRAP_CONTENT)
                view.bind(emoteSpamRow(ChatMessageId("mixed"), listOf(first, second, first, second)))
                layoutForTouch(view)
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(bitmap)
                    view.draw(canvas)
                    assertEquals(2, created.size)
                    val checks = created.map { it.runningChecks }
                    view.draw(canvas)
                    created.forEachIndexed { index, image ->
                        assertEquals(1, image.runningChecks - checks[index])
                        assertEquals(4, image.drawCount)
                    }
                } finally {
                    view.recycle()
                    bitmap.recycle()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun rebindPreservesAnimationUntilItIsDisabledOrReplaced() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val created = mutableListOf<RecordingAnimatedDrawable>()
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { RecordingAnimatedDrawable().also { created.add(it) } }
        })
        val spec = ChatAssetSpec(ChatAssetKey("rebind"), 20, 20, 28)
        try {
            runOnMain {
                val view = TestTextView(context, repository)
                fun drawEmote() {
                    val text = view.text as Spanned
                    val span = text.getSpans(0, text.length, ReplacementSpan::class.java).single()
                    draw(span, text, Paint.FontMetricsInt()).recycle()
                }
                view.bind(row(spec))
                drawEmote()
                view.attachedForTest()
                try {
                    val first = created.single()
                    assertTrue(first.isRunning)
                    view.bind(row(spec, username = "changed"))
                    drawEmote()
                    assertEquals(1, created.size)
                    assertEquals(1, first.startCount)
                    assertEquals(0, first.stopCount)
                    view.bind(row(spec, animated = false))
                    assertEquals(1, first.stopCount)
                    assertEquals(null, first.callback)
                    view.bind(row(spec))
                    drawEmote()
                    val second = created.last()
                    assertTrue(second.isRunning)
                    view.bind(row(spec, id = ChatMessageId("other")))
                    assertEquals(1, second.stopCount)
                    assertEquals(null, second.callback)
                } finally {
                    view.detachedForTest()
                    view.recycle()
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun recycledRowsReleaseOnlyTheirOwnSharedAnimation() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val shared = RecordingAnimatedDrawable()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { ChatImageHandle { shared } })
        val spec = ChatAssetSpec(ChatAssetKey("shared"), 20, 20, 28)
        try {
            runOnMain {
                val views = List(3) { TestTextView(context, repository) }
                val (first, second, third) = views
                try {
                    views.forEachIndexed { index, view ->
                        view.bind(row(spec.copy(targetHeight = 28 + index), id = ChatMessageId("shared-$index")))
                        view.attachedForTest()
                        val text = view.text as Spanned
                        val span = text.getSpans(0, text.length, ReplacementSpan::class.java).single()
                        val before = view.invalidations
                        draw(span, text, Paint.FontMetricsInt()).recycle()
                        assertEquals(before, view.invalidations)
                        assertEquals(28 + index, shared.bounds.height())
                    }
                    assertTrue(shared.callback === first)
                    val before = second.invalidations
                    shared.invalidateSelf()
                    assertTrue(second.invalidations > before)
                    third.setAnimateGifs(false)
                    val disabled = third.invalidations
                    shared.invalidateSelf()
                    assertEquals(disabled, third.invalidations)
                    third.setAnimateGifs(true)
                    first.detachedForTest()
                    first.recycle()
                    assertTrue(shared.callback === second || shared.callback === third)
                    second.recycle()
                    assertTrue(shared.callback === third)
                    assertEquals(1, shared.startCount)
                    assertEquals(0, shared.stopCount)
                    third.setRenderingActive(false)
                    assertEquals(1, shared.stopCount)
                    assertEquals(null, shared.callback)
                    assertEquals(null, shared.callbackAtStop)
                } finally {
                    second.detachedForTest()
                    third.detachedForTest()
                    views.forEach { it.recycle() }
                }
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun repeatedEmotesDoNotChangeDrawableBoundsEveryFrame() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var animated: RecordingAnimatedDrawable
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { RecordingAnimatedDrawable().also { animated = it } }
        })
        val view = TestTextView(context, repository)
        val spec = ChatAssetSpec(ChatAssetKey("repeated-animation"), 20, 20, 28)
        try {
            runOnMain {
                view.bind(emoteSpamRow(ChatMessageId("repeated"), listOf(spec, spec, spec)))
                val text = view.text as Spanned
                val spans = text.getSpans(0, text.length, ReplacementSpan::class.java)
                val bitmap = Bitmap.createBitmap(200, 60, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(bitmap)
                repeat(10) {
                    spans.forEachIndexed { index, span ->
                        span.draw(canvas, text, 0, text.length, index * 40f, 0, 28, 40, Paint())
                    }
                }
                assertEquals(1, animated.boundsChangeCount)
                view.recycle()
                bitmap.recycle()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun accessibilityClickUsesTheCurrentMessage() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        try {
            runOnMain {
                val view = TestTextView(context, repository)
                val clicked = mutableListOf<ChatMessageId>()
                view.setMessageClickCallback { clicked += it }
                view.bind(textRow("hello", ChatMessageId("first")))
                view.bind(textRow("hello again", ChatMessageId("second")))
                assertTrue(view.performAccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK, null))
                assertEquals(listOf(ChatMessageId("second")), clicked)
                view.recycle()
            }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun plainRowTapOpensTheProfileExactlyOnce() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        var clicks = 0
        try {
            runOnMain {
                view.setMessageClickCallback { clicks++ }
                view.layoutParams = ViewGroup.LayoutParams(600, 200)
                view.bind(textRow("plain row", ChatMessageId("plain")))
                layoutForTouch(view)
                dispatchTap(view, 12f, 12f)
            }
            assertEquals(1, clicks)
        } finally {
            runOnMain { view.recycle() }
            scope.cancel()
        }
    }

    @Test
    fun urlTapInvokesOnlyTheUrlSpan() {
        val recordingContext = RecordingContext(InstrumentationRegistry.getInstrumentation().targetContext)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(recordingContext, repository)
        var profileClicks = 0
        try {
            runOnMain {
                view.setMessageClickCallback { profileClicks++ }
                view.layoutParams = ViewGroup.LayoutParams(600, 200)
                view.bind(textRow("https://example.com/watch?v=42"))
                layoutForTouch(view)
                val spanned = view.text as Spanned
                val url = spanned.getSpans(0, spanned.length, URLSpan::class.java).single()
                dispatchTapOnSpan(view, url)
            }
            assertEquals(0, profileClicks)
            assertEquals("https://example.com/watch?v=42", recordingContext.startedIntent?.data?.toString())
        } finally {
            runOnMain { view.recycle() }
            scope.cancel()
        }
    }

    @Test
    fun emoteTapInvokesOnlyTheEmoteSpan() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val interaction = ChatEmoteInteraction(
            id = "tap-emote",
            name = "Tap",
            url = "https://cdn.example.test/tap.webp",
            animated = false,
            provider = ChatAssetProvider.BTTV,
            scope = ChatEmoteScope.CHANNEL,
        )
        var profileClicks = 0
        var emoteClicks = 0
        try {
            runOnMain {
                view.setMessageClickCallback { profileClicks++ }
                view.setInteractionCallbacks(null, { emoteClicks++ })
                view.layoutParams = ViewGroup.LayoutParams(600, 200)
                view.bind(row(ChatAssetSpec(ChatAssetKey("tap-emote"), 16, 16, 24), interaction = interaction))
                layoutForTouch(view)
                val spanned = view.text as Spanned
                val emote = spanned.getSpans(0, spanned.length, ClickableSpan::class.java).single()
                dispatchTapOnSpan(view, emote)
            }
            assertEquals(0, profileClicks)
            assertEquals(1, emoteClicks)
        } finally {
            runOnMain { view.recycle() }
            scope.cancel()
        }
    }

    @Test
    fun profileGestureAccessibilityActivationInvokesProfileCallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val interaction = ChatEmoteInteraction(
            id = "accessibility-profile-emote",
            name = "Accessible",
            url = "https://cdn.example.test/accessibility-profile.webp",
            animated = false,
            provider = ChatAssetProvider.BTTV,
            scope = ChatEmoteScope.CHANNEL,
        )
        var profileClicks = 0
        try {
            runOnMain {
                view.setInteractionCallbacks(
                    onMessageLongClick = null,
                    onEmoteClick = null,
                    onEmoteMessageClick = { profileClicks++ },
                )
                view.bind(row(ChatAssetSpec(ChatAssetKey("accessibility-profile"), 16, 16, 24), interaction = interaction))
                val span = (view.text as Spanned).getSpans(0, view.text.length, ClickableSpan::class.java).single()
                span.onClick(view)
            }
            assertEquals(1, profileClicks)
        } finally {
            runOnMain { view.recycle() }
            scope.cancel()
        }
    }

    @Test
    fun animatedDrawableIsVerifiedAndFollowsAttachDetachLifecycle() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var animated: RecordingAnimatedDrawable
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { RecordingAnimatedDrawable().also { animated = it } }
        })
        val view = TestTextView(context, repository)
        val spec = ChatAssetSpec(ChatAssetKey("animated"), 20, 20, 28)
        runOnMain {
            view.bind(row(spec))
            val spanned = view.text as Spanned
            val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
            val metrics = Paint.FontMetricsInt()
            draw(span, spanned, metrics)
            assertNotNull(animated)
            view.attachedForTest()
            assertTrue(animated.startCount > 0)
            assertTrue(view.verifyForTest(animated))
            animated.invalidateSelf()
            animated.scheduleSelf({}, 0L)
            view.detachedForTest()
            assertTrue(animated.stopCount > 0)
            assertEquals(null, animated.callbackAtStop)
            assertEquals(null, animated.callback)
            val starts = animated.startCount
            view.attachedForTest()
            assertTrue(animated.startCount > starts)
            view.detachedForTest()
            assertTrue(!animated.isRunning)
        }
        scope.cancel()
    }

    @Test
    fun disabledAnimationStaysStoppedAcrossHideAndWindowLifecycle() {
        checkDisabledAnimation(globalEnabled = false, modelEnabled = true)
        checkDisabledAnimation(globalEnabled = true, modelEnabled = false)
    }

    private fun checkDisabledAnimation(globalEnabled: Boolean, modelEnabled: Boolean) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        lateinit var animated: RecordingAnimatedDrawable
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            ChatImageHandle { RecordingAnimatedDrawable().also { animated = it } }
        })
        val view = TestTextView(context, repository)
        val spec = ChatAssetSpec(ChatAssetKey("disabled-animation"), 20, 20, 28)
        runOnMain {
            view.setAnimateGifs(globalEnabled)
            view.bind(row(spec, animated = modelEnabled))
            val spanned = view.text as Spanned
            val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
            draw(span, spanned, Paint.FontMetricsInt())
            view.attachedForTest()
            view.setRenderingActive(false)
            view.setRenderingActive(true)
            view.detachedForTest()
            view.attachedForTest()
            assertEquals(0, animated.startCount)
        }
        scope.cancel()
    }

    @Test
    fun replayPauseKeepsRowsBoundAndRespectsAnimationPreferenceOnResume() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val drawable = RecordingAnimatedDrawable()
        val repository = ChatAssetRepository(scope, ChatAssetLoader { ChatImageHandle { drawable } })
        val adapter = ChatTimelineAdapter(repository, 14f, animateGifs = true)
        val spec = ChatAssetSpec(ChatAssetKey("pause-replay"), 16, 16, 24)
        val attached = attachView(repository)
        lateinit var list: RecyclerView
        try {
            runOnMain {
                val host = attached.view.parent as FrameLayout
                list = RecyclerView(host.context).apply {
                    itemAnimator = null
                    layoutManager = LinearLayoutManager(context)
                }
                list.adapter = adapter
                host.addView(list, FrameLayout.LayoutParams(600, 300))
                adapter.replaceAll(List(60) { row(spec, id = ChatMessageId("message-$it")) })
            }
            awaitPreDraw(list)
            awaitPreDraw(list)
            runOnMain {
                assertTrue(drawable.isRunning)
                val first = list.getChildAt(0) as ChatMessageTextView
                val text = first.text
                adapter.setReplayAnimationsPaused(list, true)
                adapter.setReplayAnimationsPaused(list, true)
                assertFalse(drawable.isRunning)
                assertEquals(null, drawable.callback)
                assertTrue(first.text === text)
                assertFalse(list.hasPendingAdapterUpdates())
                list.scrollToPosition(59)
            }
            awaitPreDraw(list)
            runOnMain {
                assertTrue(list.findViewHolderForAdapterPosition(59) != null)
                assertFalse(drawable.isRunning)
                list.scrollToPosition(0)
            }
            awaitPreDraw(list)
            runOnMain {
                assertFalse(drawable.isRunning)
                adapter.setReplayAnimationsPaused(list, false)
                assertTrue(drawable.isRunning)
                adapter.setReplayAnimationsPaused(list, true)
                adapter.setAnimateGifs(false)
                adapter.setReplayAnimationsPaused(list, false)
                assertFalse(drawable.isRunning)
                assertEquals(60, adapter.itemCount)
            }
        } finally {
            runOnMain {
                list.adapter = null
                (list.parent as? FrameLayout)?.removeView(list)
            }
            attached.close()
            scope.cancel()
        }
    }

    @Test
    fun adapterAppliesRuntimeAnimationSettingToReboundRows() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val adapter = ChatTimelineAdapter(repository, textSizeSp = 14f, animateGifs = true)
        val row = row(ChatAssetSpec(ChatAssetKey("plain"), 16, 16, 24))
        lateinit var holder: ChatTimelineAdapter.Holder

        runOnMain {
            holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
            adapter.replaceAll(listOf(row))
        }

        fun boundAnimationState(): Boolean {
            runOnMain { adapter.onBindViewHolder(holder, 0) }
            val field = ChatMessageTextView::class.java.getDeclaredField("animateGifs")
            field.isAccessible = true
            return field.getBoolean(holder.view)
        }

        assertTrue(boundAnimationState())
        runOnMain { adapter.setAnimateGifs(false) }
        assertTrue(!boundAnimationState())
        runOnMain { adapter.setAnimateGifs(true) }
        assertTrue(boundAnimationState())
        scope.cancel()
    }

    @Test
    fun emoteSpanInvokesOnlyEmoteCallbackAndLongPressInvokesMessageCallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val interaction = ChatEmoteInteraction(
            id = "emote-id",
            name = "Party",
            url = "https://cdn.example.test/party.webp",
            animated = false,
            provider = ChatAssetProvider.BTTV,
            scope = ChatEmoteScope.CHANNEL,
        )
        var messageClicks = 0
        var emoteClicks = 0
        var clickedInteraction: ChatEmoteInteraction? = null

        runOnMain {
            view.setInteractionCallbacks(
                onMessageLongClick = { messageClicks++ },
                onEmoteClick = {
                    emoteClicks++
                    clickedInteraction = it
                },
            )
            view.bind(row(ChatAssetSpec(ChatAssetKey("party"), 16, 16, 24), interaction = interaction))
            val spanned = view.text as Spanned
            val clickables = spanned.getSpans(0, spanned.length, ClickableSpan::class.java)
            assertEquals(1, clickables.size)
            clickables.single().onClick(view)
            assertEquals(1, emoteClicks)
            assertEquals(interaction, clickedInteraction)
            assertEquals(0, messageClicks)

            assertTrue(view.performLongClick())
            assertEquals(1, messageClicks)
            assertEquals(1, emoteClicks)
        }
        scope.cancel()
    }

    @Test
    fun realLongPressOnEmoteSuppressesSpanActionUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val interaction = ChatEmoteInteraction(
            id = "gesture-emote",
            name = "Gesture",
            url = "https://cdn.example.test/gesture.webp",
            animated = false,
            provider = ChatAssetProvider.SEVEN_TV,
            scope = ChatEmoteScope.CHANNEL,
        )
        var messageClicks = 0
        var emoteClicks = 0
        runOnMain {
            view.layoutParams = ViewGroup.LayoutParams(200, 80)
            view.setInteractionCallbacks({ messageClicks++ }, { emoteClicks++ })
            view.bind(row(ChatAssetSpec(ChatAssetKey("gesture"), 16, 16, 24), interaction = interaction))
            view.measure(
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 200, 80)
            val now = android.os.SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, 8f, 40f, 0))
        }
        Thread.sleep((ViewConfiguration.getLongPressTimeout() + 150).toLong())
        runOnMain {
            val now = android.os.SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, 8f, 40f, 0))
        }
        assertEquals(1, messageClicks)
        assertEquals(0, emoteClicks)
        scope.cancel()
    }

    @Test
    fun configuredEmoteLongPressInvokesOnlyEmoteLongCallback() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val interaction = ChatEmoteInteraction(
            id = "configured-long-emote",
            name = "ConfiguredLong",
            url = "https://cdn.example.test/configured-long.webp",
            animated = false,
            provider = ChatAssetProvider.BTTV,
            scope = ChatEmoteScope.CHANNEL,
        )
        var messageClicks = 0
        var emoteClicks = 0
        var emoteLongClicks = 0
        runOnMain {
            view.layoutParams = ViewGroup.LayoutParams(200, 80)
            view.setInteractionCallbacks(
                onMessageLongClick = { messageClicks++ },
                onEmoteClick = { emoteClicks++ },
                onEmoteLongClick = { emoteLongClicks++ },
            )
            view.bind(row(ChatAssetSpec(ChatAssetKey("configured-long"), 16, 16, 24), interaction = interaction))
            view.measure(
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 200, 80)
            val span = (view.text as Spanned).getSpans(0, view.text.length, ClickableSpan::class.java).single()
            val (x, y) = spanCenter(view, span)
            val now = android.os.SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0))
        }
        Thread.sleep((ViewConfiguration.getLongPressTimeout() + 150).toLong())
        runOnMain {
            val now = android.os.SystemClock.uptimeMillis()
            val span = (view.text as Spanned).getSpans(0, view.text.length, ClickableSpan::class.java).single()
            val (x, y) = spanCenter(view, span)
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, x, y, 0))
        }
        assertEquals(0, messageClicks)
        assertEquals(0, emoteClicks)
        assertEquals(1, emoteLongClicks)
        scope.cancel()
    }

    @Test
    fun profileTapOnlyLongPressDoesNotFallThroughToProfileTap() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val interaction = ChatEmoteInteraction(
            id = "profile-tap-only-emote",
            name = "ProfileTapOnly",
            url = "https://cdn.example.test/profile-tap-only.webp",
            animated = false,
            provider = ChatAssetProvider.BTTV,
            scope = ChatEmoteScope.CHANNEL,
        )
        var profileClicks = 0
        runOnMain {
            view.layoutParams = ViewGroup.LayoutParams(200, 80)
            view.setInteractionCallbacks(
                onMessageLongClick = null,
                onEmoteClick = null,
                onEmoteMessageClick = { profileClicks++ },
                onEmoteMessageLongClick = {},
            )
            view.bind(row(ChatAssetSpec(ChatAssetKey("profile-tap-only"), 16, 16, 24), interaction = interaction))
            view.measure(
                View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY),
            )
            view.layout(0, 0, 200, 80)
            val span = (view.text as Spanned).getSpans(0, view.text.length, ClickableSpan::class.java).single()
            val (x, y) = spanCenter(view, span)
            val now = android.os.SystemClock.uptimeMillis()
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0))
        }
        Thread.sleep((ViewConfiguration.getLongPressTimeout() + 150).toLong())
        runOnMain {
            val now = android.os.SystemClock.uptimeMillis()
            val span = (view.text as Spanned).getSpans(0, view.text.length, ClickableSpan::class.java).single()
            val (x, y) = spanCenter(view, span)
            view.dispatchTouchEvent(MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, x, y, 0))
        }
        assertEquals(0, profileClicks)
        scope.cancel()
    }

    @Test
    fun plainTextHasNoHitTargetAndUrlsBecomeClickableOnRebind() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        var emoteClicks = 0

        runOnMain {
            view.setInteractionCallbacks(null, { emoteClicks++ })
            view.bind(textRow("user: ordinary text \uD83D\uDE03").copy(timestampText = "09:39"))
            val spanned = view.text as Spanned
            assertEquals(0, spanned.getSpans(0, spanned.length, ClickableSpan::class.java).size)
            assertEquals(0, emoteClicks)

            for (url in listOf("https://localhost", "example.com", "https://b\u00fccher.de")) {
                view.bind(textRow(url).copy(timestampText = "09:39"))
                val text = view.text as Spanned
                val span = text.getSpans(0, text.length, URLSpan::class.java).single()
                assertEquals(url, text.subSequence(text.getSpanStart(span), text.getSpanEnd(span)).toString())
            }

            view.bind(textRow("Visit https://example.com/watch?v=42 or www.example.com."))
            val linked = view.text as Spanned
            val urls = linked.getSpans(0, linked.length, URLSpan::class.java)
                .sortedBy(linked::getSpanStart)
            assertEquals(2, urls.size)
            assertEquals("https://example.com/watch?v=42", urls[0].url)
            assertEquals("http://www.example.com", urls[1].url)
        }
        scope.cancel()
    }

    @Test
    fun gifSpanInvokesGifCallbackWithItsDescriptionAndUrl() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val interaction = ChatGifInteraction(
            id = "gif-id",
            description = "Joe Biden Vote GIF by Creative Courage",
            url = "https://media.example.test/joe.gif?token=a%26b&format=gif",
        )
        var clicked: ChatGifInteraction? = null

        runOnMain {
            view.setInteractionCallbacks(null, null) { clicked = it }
            view.bind(
                ChatRowUiModel(
                    id = ChatMessageId("gif-row"), channelId = "channel", timestampText = null,
                    pieces = listOf(
                        ChatPiece.Gif(
                            asset = ChatAssetSpec(ChatAssetKey("gif"), 16, 9, 180),
                            url = interaction.url,
                            fallback = interaction.description,
                            interaction = interaction,
                        ),
                    ),
                    background = 0xff101010.toInt(), accessibilityText = interaction.description,
                    reply = null, source = null, isAction = false,
                ),
            )
            val spanned = view.text as Spanned
            val clickable = spanned.getSpans(0, spanned.length, ClickableSpan::class.java).single()
            clickable.onClick(view)
        }

        assertEquals(interaction, clicked)
        scope.cancel()
    }

    @Test
    fun recycledHolderCallbacksUseTheNewlyBoundMessageId() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val clickedIds = mutableListOf<ChatMessageId>()
        val adapter = ChatTimelineAdapter(
            repository,
            textSizeSp = 14f,
            animateGifs = true,
            onMessageLongClick = { clickedIds += it },
        )
        runOnMain {
            val holder = adapter.onCreateViewHolder(FrameLayout(context), 0)
            for (id in listOf("first", "second")) {
                adapter.replaceAll(listOf(textRow(id, ChatMessageId(id))))
                adapter.onBindViewHolder(holder, 0)
                assertTrue(holder.view.performLongClick())
            }
        }
        assertEquals(listOf(ChatMessageId("first"), ChatMessageId("second")), clickedIds)
        scope.cancel()
    }

    @Test
    fun largerOverlayStaysInsideReservedCompositionBox() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val spec = ChatAssetSpec(
            ChatAssetKey("base"), 16, 16, 24,
            overlays = listOf(ChatAssetSpec(ChatAssetKey("overlay"), 80, 20, 24)),
        )
        runOnMain {
            view.bind(row(spec))
            val spanned = view.text as Spanned
            val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
            val metrics = Paint.FontMetricsInt()
            assertEquals(spec.compositionWidth, span.getSize(Paint(), spanned, 0, 1, metrics))
            assertTrue(metrics.descent - metrics.ascent >= spec.compositionHeight)
            draw(span, spanned, metrics)
        }
        scope.cancel()
    }

    @Test
    fun nativeDimensionsAreAppliedAndRepublishedOnRebind() {
        decodedNativeDimensionsReplaceFallbackLayoutOnce()
        sameKeyReadyRebindRepublishesIntrinsicDimensions()
    }

    private fun decodedNativeDimensionsReplaceFallbackLayoutOnce() {
        ChatAssetDimensionsResolver.clearForTests()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val key = ChatAssetKey("https://static-cdn.jtvnw.net/emoticons/v2/native/default/dark/3.0")
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            object : ChatImageHandle {
                override fun newDrawable() = SolidDrawable(Color.GREEN)
                override fun intrinsicDimensions() = ChatAssetDimensions(112, 56)
            }
        })
        val attached = attachView(repository)
        try {
            val fallback = ChatAssetSpec(
                key = key,
                sourceWidth = 56,
                sourceHeight = 56,
                targetHeight = 28,
                dimensionsAreAuthoritative = false,
            )
            runOnMain { attached.view.bind(row(fallback, animated = false)) }
            awaitSettled(repository, listOf(key))
            awaitPreDraw(attached.view)

            val spanWidth = runOnMainValue {
                val spanned = attached.view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                span.getSize(Paint(), spanned, 0, 1, Paint.FontMetricsInt())
            }
            assertEquals(56, spanWidth)
        } finally {
            attached.close()
            scope.cancel()
            ChatAssetDimensionsResolver.clearForTests()
        }
    }

    private fun sameKeyReadyRebindRepublishesIntrinsicDimensions() {
        ChatAssetDimensionsResolver.clearForTests()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val key = ChatAssetKey("https://static-cdn.jtvnw.net/emoticons/v2/rebind/default/dark/3.0")
        val repository = ChatAssetRepository(scope, ChatAssetLoader {
            object : ChatImageHandle {
                override fun newDrawable() = SolidDrawable(Color.GREEN)
                override fun intrinsicDimensions() = ChatAssetDimensions(112, 56)
            }
        })
        val attached = attachView(repository)
        try {
            val fallback = ChatAssetSpec(
                key = key,
                sourceWidth = 56,
                sourceHeight = 56,
                targetHeight = 28,
                dimensionsAreAuthoritative = false,
            )
            runOnMain { attached.view.bind(row(fallback, animated = false)) }
            awaitSettled(repository, listOf(key))
            awaitPreDraw(attached.view)

            ChatAssetDimensionsResolver.clearForTests()
            runOnMain { attached.view.bind(row(fallback, animated = false)) }
            awaitPreDraw(attached.view)

            val spanWidth = runOnMainValue {
                val spanned = attached.view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                span.getSize(Paint(), spanned, 0, 1, Paint.FontMetricsInt())
            }
            assertEquals(56, spanWidth)
        } finally {
            attached.close()
            scope.cancel()
            ChatAssetDimensionsResolver.clearForTests()
        }
    }

    @Test
    fun compositeAssetUsesOneFallbackUntilEveryLayerIsReady() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val spec = ChatAssetSpec(
            ChatAssetKey("base"), 16, 16, 24,
            overlays = listOf(
                ChatAssetSpec(ChatAssetKey("overlay-1"), 80, 20, 24),
                ChatAssetSpec(ChatAssetKey("overlay-2"), 24, 40, 24),
            ),
        )

        val cases = listOf(
            mapOf("base" to Color.RED),
            mapOf("overlay-1" to Color.BLUE, "overlay-2" to Color.GREEN),
            mapOf("base" to Color.RED, "overlay-1" to Color.BLUE),
            mapOf("base" to Color.RED, "overlay-1" to Color.BLUE, "overlay-2" to Color.GREEN),
        )
        cases.forEachIndexed { index, available ->
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val repository = ChatAssetRepository(scope, ChatAssetLoader { key ->
                available[key.value]?.let { color -> ChatImageHandle { SolidDrawable(color) } }
            })
            val view = TestTextView(context, repository)
            runOnMain { view.bind(row(spec)) }
            awaitSettled(repository, spec.allKeysForTest())
            val bitmap = runOnMainResult {
                val spanned = view.text as Spanned
                val span = spanned.getSpans(0, spanned.length, ReplacementSpan::class.java).single()
                draw(span, spanned, Paint.FontMetricsInt())
            }
            if (index < cases.lastIndex) {
                assertTrue(!containsColor(bitmap, Color.RED))
                assertTrue(!containsColor(bitmap, Color.BLUE))
            } else {
                assertTrue(containsColor(bitmap, Color.GREEN))
            }
            scope.cancel()
        }
    }

    @Test
    fun rebindAndAttachKeepOnlyOneObserverForTheCurrentRow() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        val repository = ChatAssetRepository(scope, ChatAssetLoader { null })
        val view = TestTextView(context, repository)
        val first = ChatAssetSpec(ChatAssetKey("first"), 16, 16, 24)
        val second = ChatAssetSpec(ChatAssetKey("second"), 16, 16, 24)
        runOnMain {
            view.bind(row(first, id = ChatMessageId("first-row")))
            assertEquals(1, repository.observerCount(first.key))
            view.bind(row(second, id = ChatMessageId("second-row")))
            assertEquals(0, repository.observerCount(first.key))
            assertEquals(1, repository.observerCount(second.key))
            view.attachedForTest()
            assertEquals(1, repository.observerCount(second.key))
            view.detachedForTest()
            assertEquals(0, repository.observerCount(second.key))
        }
        scope.cancel()
    }

    private fun row(
        spec: ChatAssetSpec,
        username: String? = null,
        interaction: ChatEmoteInteraction? = null,
        fallback: String = ":asset:",
        animated: Boolean = true,
        id: ChatMessageId = ChatMessageId("row"),
    ) = ChatRowUiModel(
        id = id, channelId = "channel", timestampText = null,
        pieces = buildList {
            username?.let { add(ChatPiece.Username(it, 0xffff8a80.toInt())) }
            add(ChatPiece.Emote(spec, fallback, animated = animated, interaction = interaction))
        },
        background = 0xff101010.toInt(), accessibilityText = "row", reply = null,
        source = null, isAction = false,
    )

    private fun emoteSpamRow(id: ChatMessageId, specs: List<ChatAssetSpec>) = ChatRowUiModel(
        id = id,
        channelId = "channel",
        timestampText = null,
        pieces = buildList {
            add(ChatPiece.Username("login", 0xffff8a80.toInt()))
            specs.forEachIndexed { index, spec ->
                if (index > 0) add(ChatPiece.Text(" "))
                add(ChatPiece.Emote(spec, "EMOTE_$index", animated = false))
            }
        },
        background = 0xff101010.toInt(),
        accessibilityText = "emote spam",
        reply = null,
        source = null,
        isAction = false,
    )

    private fun eventRow(
        style: ChatEventVisualStyle,
        title: String = "Event title",
    ): ChatRowUiModel {
        val event = ChatEventPresentation(
            kind = ChatEventKind.NOTICE,
            visualStyle = style,
            icon = null,
            titlePieces = listOf(ChatPiece.Text(title, bold = true)),
            accessibilityText = title,
        )
        return ChatRowUiModel(
            id = ChatMessageId("event-row"),
            channelId = "channel",
            timestampText = null,
            pieces = event.flatten(),
            background = 0xff101010.toInt(),
            backgroundStyle = ChatRowBackground.EVENT,
            eventPresentation = event,
            accessibilityText = title,
            reply = null,
            source = null,
            isAction = false,
        )
    }

    private fun badgeRow(spec: ChatAssetSpec, name: String) = ChatRowUiModel(
        id = ChatMessageId("badge-row"),
        channelId = "channel",
        timestampText = null,
        pieces = listOf(
            ChatPiece.Badge(
                spec,
                ChatEmoteInteraction(
                    id = "badge-id",
                    name = name,
                    url = spec.key.value,
                    animated = false,
                    provider = ChatAssetProvider.TWITCH,
                    scope = null,
                ),
            ),
        ),
        background = 0xff101010.toInt(),
        accessibilityText = name,
        reply = null,
        source = null,
        isAction = false,
    )

    private fun textRow(value: String, id: ChatMessageId = ChatMessageId("text")) = ChatRowUiModel(
        id = id, channelId = "channel", timestampText = null,
        pieces = listOf(ChatPiece.Text(value)),
        background = 0xff101010.toInt(), accessibilityText = value, reply = null,
        source = null, isAction = false,
    )

    private fun draw(span: ReplacementSpan, text: Spanned, metrics: Paint.FontMetricsInt): Bitmap {
        val bitmap = Bitmap.createBitmap(256, 128, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        span.draw(canvas, text, 0, 1, 8f, 8, 64, 72, Paint())
        return bitmap
    }

    private fun drawView(view: ChatMessageTextView, width: Int, drawCount: AtomicInteger): DrawnView {
        drawCount.set(0)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, width, view.measuredHeight)
        val bitmap = Bitmap.createBitmap(width, view.measuredHeight.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        return DrawnView(drawCount.get(), view.layout.lineCount)
    }

    private data class DrawnView(val draws: Int, val lines: Int)

    private fun hasVisiblePixels(bitmap: Bitmap): Boolean {
        for (x in 0 until bitmap.width) {
            for (y in 0 until bitmap.height) {
                if (bitmap.getPixel(x, y) != Color.TRANSPARENT) return true
            }
        }
        return false
    }

    private fun awaitSettled(repository: ChatAssetRepository, keys: List<ChatAssetKey>) = runBlocking {
        withTimeout(2_000) {
            while (keys.any { repository.peek(it) is ChatAssetState.Missing || repository.peek(it) is ChatAssetState.Loading }) {
                delay(1)
            }
        }
    }

    private fun awaitAssetRequested(repository: ChatAssetRepository, key: ChatAssetKey) = runBlocking {
        withTimeout(2_000) {
            while (repository.peek(key) is ChatAssetState.Missing) delay(1)
        }
    }

    private fun awaitPresentationTerminal(repository: ChatAssetRepository, keys: List<ChatAssetKey>) = runBlocking {
        withTimeout(2_000) {
            while (keys.any { key ->
                    when (val state = repository.peek(key)) {
                        ChatAssetState.Missing,
                        ChatAssetState.Loading -> true
                        is ChatAssetState.Ready -> false
                        is ChatAssetState.Failed -> !state.isPresentationTerminal
                    }
                }
            ) delay(1)
        }
    }

    private fun ChatAssetSpec.allKeysForTest(): List<ChatAssetKey> =
        listOf(key) + overlays.flatMap { it.allKeysForTest() }

    private fun runOnMainResult(block: () -> Bitmap): Bitmap {
        var result: Bitmap? = null
        runOnMain { result = block() }
        return checkNotNull(result)
    }

    private fun <T> runOnMainValue(block: () -> T): T {
        var result: T? = null
        runOnMain { result = block() }
        return checkNotNull(result)
    }

    private fun containsColor(bitmap: Bitmap, color: Int): Boolean {
        for (x in 0 until bitmap.width) {
            for (y in 0 until bitmap.height) {
                if (bitmap.getPixel(x, y) == color) return true
            }
        }
        return false
    }

    private fun runOnMain(block: () -> Unit) =
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun layoutForTouch(view: View) {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.AT_MOST),
        )
        view.layout(0, 0, 600, view.measuredHeight)
    }

    private fun dispatchTap(view: View, x: Float, y: Float) {
        val downTime = android.os.SystemClock.uptimeMillis()
        check(view.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, x, y, 0)))
        check(view.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 20, MotionEvent.ACTION_UP, x, y, 0)))
    }

    private fun dispatchTapOnSpan(view: ChatMessageTextView, span: ClickableSpan) {
        val (x, y) = spanCenter(view, span)
        dispatchTap(view, x, y)
    }

    private fun spanCenter(view: ChatMessageTextView, span: ClickableSpan): Pair<Float, Float> {
        val spanned = view.text as Spanned
        val textLayout = checkNotNull(view.layout)
        val start = spanned.getSpanStart(span)
        val end = spanned.getSpanEnd(span)
        val line = textLayout.getLineForOffset(start)
        val x = view.totalPaddingLeft +
            (textLayout.getPrimaryHorizontal(start) + textLayout.getPrimaryHorizontal(end)) / 2f
        val y = view.totalPaddingTop + (textLayout.getLineTop(line) + textLayout.getLineBottom(line)) / 2f
        return x to y
    }

    private suspend fun awaitAtlasFrame(view: ChatMessageTextView, matches: (IntArray) -> Boolean) {
        val rect = runOnMainValue {
            assertTrue(view.isHardwareAccelerated)
            val location = IntArray(2)
            view.getLocationInWindow(location)
            Rect(0, 0, view.width, view.height).apply { offset(location[0], location[1]) }
        }
        lateinit var window: android.view.Window
        requireNotNull(host).onActivity { window = it.window }
        val bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
        val pixels = IntArray(bitmap.width * bitmap.height)
        val handler = Handler(Looper.getMainLooper())
        withTimeout(5_000) {
            while (true) {
                val copied = CompletableDeferred<Int>()
                PixelCopy.request(window, Rect(rect), bitmap, { copied.complete(it) }, handler)
                assertEquals(PixelCopy.SUCCESS, copied.await())
                bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                if (matches(pixels)) break
                delay(32)
            }
        }
    }

    private fun awaitPreDraw(view: View) {
        val drawn = CountDownLatch(1)
        runOnMain {
            view.doOnPreDraw { drawn.countDown() }
            view.requestLayout()
            view.invalidate()
        }
        assertTrue(drawn.await(2, TimeUnit.SECONDS))
    }

    private fun awaitRenderedComposition(view: ChatMessageTextView) = runBlocking {
        withTimeout(2_000) {
            while (!runOnMainValue {
                    val spanned = view.text as? Spanned ?: return@runOnMainValue false
                    val span = spanned
                        .getSpans(0, spanned.length, ReplacementSpan::class.java)
                        .singleOrNull()
                        ?: return@runOnMainValue false
                    val bitmap = draw(span, spanned, Paint.FontMetricsInt())
                    containsColor(bitmap, Color.GREEN)
                }
            ) {
                awaitPreDraw(view)
                delay(1)
            }
        }
    }

    private fun attachView(
        repository: ChatAssetRepository,
        clipPreviews: ChatClipPreviewRepository? = null,
    ): AttachedTestView {
        val scenario = host ?: ActivityScenario.launch<ChatMessageTextViewTestActivity>(
            Intent(InstrumentationRegistry.getInstrumentation().targetContext, ChatMessageTextViewTestActivity::class.java),
        ).also { host = it }
        lateinit var view: TestTextView
        scenario.onActivity { activity ->
            view = TestTextView(activity, repository, clipPreviews)
            activity.root.addView(view, FrameLayout.LayoutParams(600, 400))
        }
        return AttachedTestView(view)
    }

    private class AttachedTestView(val view: TestTextView) {
        fun close() {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                view.recycle()
                (view.parent as? FrameLayout)?.apply {
                    removeView(view)
                    visibility = View.VISIBLE
                }
            }
        }
    }

    // Android tears down activities between tests. Share the empty window only
    // within one scenario, with a new row and asset repository for each check.
    private var host: ActivityScenario<ChatMessageTextViewTestActivity>? = null

    @After
    fun closeHost() {
        host?.close()
    }

    private class TestTextView(
        context: Context,
        repository: ChatAssetRepository,
        clipPreviews: ChatClipPreviewRepository? = null,
    ) : ChatMessageTextView(context, repository, clipPreviews) {
        var invalidations = 0
        override fun invalidate() {
            invalidations++
            super.invalidate()
        }

        fun attachedForTest() {
            onAttachedToWindow()
            onVisibilityAggregated(true)
        }
        fun detachedForTest() = onDetachedFromWindow()
        fun verifyForTest(drawable: Drawable) = verifyDrawable(drawable)
    }

    private class RecordingContext(base: Context) : ContextWrapper(base) {
        var startedIntent: Intent? = null

        override fun startActivity(intent: Intent) {
            startedIntent = intent
        }
    }

    private class RecordingAnimatedDrawable : Drawable(), Animatable {
        var startCount = 0
        var stopCount = 0
        var callbackAtStop: Drawable.Callback? = null
        var runningChecks = 0
        var boundsChangeCount = 0
        var drawCount = 0

        override fun onBoundsChange(bounds: android.graphics.Rect) { boundsChangeCount++ }

        override fun draw(canvas: Canvas) { drawCount++ }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
        override fun start() { startCount++ }
        override fun stop() {
            callbackAtStop = callback
            stopCount++
        }
        override fun isRunning(): Boolean {
            runningChecks++
            return stopCount < startCount
        }
    }

    private class SolidDrawable(private val color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            paint.color = color
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }

    private class CountingDrawable(private val drawCount: AtomicInteger) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun draw(canvas: Canvas) {
            drawCount.incrementAndGet()
            paint.color = Color.GREEN
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) = Unit
        override fun getOpacity(): Int = PixelFormat.OPAQUE
    }
}
