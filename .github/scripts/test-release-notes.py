import subprocess
import unittest
from unittest.mock import Mock

from release_notes import MARKER, annotate, internal_only


class ReleaseNotesTest(unittest.TestCase):
    repo = "owner/Repo"
    line = "* Wait for the next frame by @user in https://github.com/owner/repo/pull/42"

    def test_only_the_internal_line_changes_and_repeating_is_safe(self):
        body = "\r\n".join([
            "## What's Changed", self.line, self.line.replace("42", "43"),
            self.line.replace("owner/", "other/"), "Manually written note",
            "**Full Changelog**: https://github.com/owner/repo/compare/a...b",
        ])
        files = Mock(side_effect=[
            [[{"filename": name, "status": "modified"} for name in [
                ".github/workflows/android.yml", "tools/debug.ps1", "docs/build.md",
                "README.md", "app/src/androidTest/Test.kt", "app/src/debug/debug.xml",
            ]]],
            [[{"filename": "app/src/test/Test.kt", "status": "added"}],
             [{"filename": "app/src/main/Player.kt", "status": "modified"}]],
        ])
        marked = annotate(body, self.repo, files)
        self.assertEqual(marked, body.replace(self.line, self.line + MARKER))
        self.assertEqual(files.call_count, 2)
        self.assertEqual(annotate(marked, self.repo, lambda *_: []), marked)

    def test_feature_can_ship_through_packaging_alone(self):
        body = self.line.replace("Wait for the next frame", "feat: Reduce app download size using Gradle packaging")
        self.assertEqual(annotate(body, self.repo, Mock(side_effect=AssertionError)), body)

    def test_renames_check_both_paths(self):
        change = {"filename": "docs/note.md", "status": "renamed"}
        self.assertFalse(internal_only([[change]]))
        change["previous_filename"] = "app/src/main/assets/note.md"
        self.assertFalse(internal_only([[change]]))
        change["previous_filename"] = "docs/old.md"
        self.assertTrue(internal_only([[change]]))

    def test_uncertain_changes_stay_visible(self):
        for pages in [
            [], [[]], None, [[{}]], [[{"filename": None}]], [[{"filename": "tools/run"}]],
            [[{"filename": "app/build.gradle.kts", "status": "modified"}]],
            [[{"filename": "app/src/testFixturesOther/foo", "status": "modified"}]],
            [[{"filename": "tools/run", "status": "added"}] * 100] * 30,
        ]:
            with self.subTest(pages=str(pages)[:50]):
                self.assertFalse(internal_only(pages))

    def test_failed_request_leaves_other_prs_independent(self):
        files = Mock(side_effect=[
            subprocess.CalledProcessError(1, ["gh"]), [[{"filename": "app/src/test/Foo.kt", "status": "added"}]],
        ])
        body = self.line + "\n" + self.line.replace("42", "43")
        self.assertEqual(annotate(body, self.repo, files), body + MARKER)


if __name__ == "__main__":
    unittest.main()
