"""Verify that the ColorOS app-switch patch changes one attribute."""

import os
import shutil
import subprocess
import unittest
from pathlib import Path

PATCHER = Path(__file__).resolve().parents[1] / "assets" / "refresh-transition.awk"
STOCK_XML = """<refresh_rate_config version="17">
  <!-- <config enableAppSwitchBoost="true" /> -->
  <cameraOverride package="com.whatsapp" />
  <config defaultRateId='1-1-2-3-5'
          maxrefreshsettings="3" deviceName="one>two"
          enableAppSwitchBoost = 'true' defaultMaxRate="120" />
  <item package="com.android.launcher" rateId="3-1-2-3" />
  <item package="com.google.android.youtube" rateId="1-1-2-3" />
</refresh_rate_config>
"""


def find_awk() -> str | None:
    git_for_windows = (
        Path(os.environ.get("ProgramFiles", "C:/Program Files"))
        / "Git"
        / "usr"
        / "bin"
        / "awk.exe"
    )
    return shutil.which("awk") or (
        str(git_for_windows) if git_for_windows.is_file() else None
    )


class RefreshTransitionTest(unittest.TestCase):
    def patch(self, source: str) -> subprocess.CompletedProcess[str]:
        awk = find_awk()
        if awk is None:
            self.skipTest("An awk executable is required")
        trailing_newline = int(source.endswith("\n"))
        return subprocess.run(
            [awk, "-v", f"trailing_newline={trailing_newline}", "-f", str(PATCHER)],
            input=source,
            capture_output=True,
            text=True,
            check=False,
        )

    def test_only_disables_the_vendor_app_switch_boost(self) -> None:
        result = self.patch(STOCK_XML)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, STOCK_XML.replace("'true'", "'false'", 1))

    def test_preserves_missing_trailing_newline(self) -> None:
        source = STOCK_XML.rstrip("\n").replace("'true'", '"true"')
        result = self.patch(source)
        self.assertEqual(result.returncode, 0, result.stderr)
        expected = source.replace('= "true" defaultMaxRate', '= "false" defaultMaxRate')
        self.assertEqual(result.stdout, expected)

    def test_preserves_an_already_disabled_boost(self) -> None:
        source = STOCK_XML.replace("'true'", "'false'", 1)
        result = self.patch(source)
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(result.stdout, source)

    def test_skips_unsupported_configs(self) -> None:
        for source in (
            STOCK_XML.replace("enableAppSwitchBoost = 'true'", ""),
            STOCK_XML.replace("enableAppSwitchBoost = 'true'", "enableAppSwitchBoost='on'"),
            STOCK_XML.replace('maxrefreshsettings="3"', ""),
            STOCK_XML.replace("</refresh_rate_config>", "<config /></refresh_rate_config>"),
            STOCK_XML.replace("</refresh_rate_config>", ""),
        ):
            with self.subTest(source=source):
                result = self.patch(source)
                self.assertNotEqual(result.returncode, 0)
                self.assertEqual(result.stdout, "")


if __name__ == "__main__":
    unittest.main()

