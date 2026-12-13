import runpy
import unittest
from pathlib import Path


signer_digest = runpy.run_path(str(Path(__file__).with_name("compress-release-apks.py")))["signer_digest"]


class SignerDigestTest(unittest.TestCase):
    def test_build_tools_36_and_37(self):
        digest = "ab" * 32
        old = f"Signer #1 certificate SHA-256 digest: {digest}"
        new = f"V2 Signer: certificate SHA-256 digest: {digest}"
        for report in (old, new, f"{old}\n{new}"):
            with self.subTest(report=report):
                self.assertEqual(digest, signer_digest(report))

    def test_rejects_missing_malformed_and_conflicting_certificates(self):
        prefix = "V2 Signer: certificate SHA-256 digest: "
        for report in ("", prefix + "abc", prefix + "a" * 64 + "\n" + prefix + "b" * 64):
            with self.subTest(report=report), self.assertRaises(ValueError):
                signer_digest(report)


if __name__ == "__main__":
    unittest.main()
