"""Regression cases for the native refresh policy patch."""

import os
import shutil
import subprocess
import unittest
import xml.etree.ElementTree as ET
from pathlib import Path

PATCHER = Path(__file__).resolve().parents[1] / "assets" / "native-refresh-policy.awk"
STOCK_XML = """<refresh_rate_config version="17">
  <!-- <item package="com.android.launcher" rateId="2-2-2-2"/> -->
  <cameraOverride package="com.whatsapp" />
  <config defaultRateId='1-1-2-3-5'
          maxrefreshsettings="3" deviceName="one>two" />
  <item package="com.android.launcher" rateId="3-1-2-3" />
  <item package="com.coloros.assistantscreen" rateId="3-1-2-3" />
  <item package="com.android.systemui" rateId="3-1-2-3-5" />
  <item package="com.google.android.youtube" rateId="1-1-2-3"></item>
  <item package="com.google.android.apps.photos" rateId="3-1-2-3" />
  <item package="com.android.launcher" activity="example.video" rateId="2-2-2-2" />
  <item package="example.player" rateId="1-1-2-3" />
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


class NativeRefreshPolicyTest(unittest.TestCase):
    def patch(self, source: str) -> subprocess.CompletedProcess[str]:
        awk = find_awk()
        if awk is None:
            self.skipTest("An awk executable is required")
        return subprocess.run(
            [awk, "-f", str(PATCHER)],
            input=source,
            capture_output=True,
            text=True,
            check=False,
            env=os.environ | {"LC_ALL": "C"},
            timeout=10,
        )

    def test_only_named_ui_camera_and_video_rules_change(self) -> None:
        result = self.patch(STOCK_XML)
        self.assertEqual(result.returncode, 0, result.stderr)
        root = ET.fromstring(result.stdout)
        config = root.find("config")
        self.assertIsNotNone(config)
        assert config is not None
        self.assertEqual(config.get("defaultRateId"), "1-1-2-7-5")
        self.assertEqual(config.get("maxrefreshsettings"), "7")
        self.assertEqual(config.get("defaultMaxRate"), "165")
        self.assertEqual(config.get("deviceName"), "one>two")

        packages = {
            item.get("package"): item.attrib
            for item in root.findall("item")
            if item.get("activity") is None
        }
        self.assertEqual(packages["com.android.launcher"]["rateId"], "3-1-2-7")
        self.assertEqual(packages["com.coloros.assistantscreen"]["rateId"], "3-1-2-7")
        self.assertEqual(packages["com.android.systemui"]["rateId"], "3-1-2-7-5")
        self.assertEqual(packages["com.oplus.camera"]["rateId"], "2-2-2-3")
        self.assertEqual(packages["com.oplus.camera"]["enableWinOverride"], "false")
        self.assertEqual(packages["app.morphe.android.youtube"]["rateId"], "1-1-2-3")
        self.assertEqual(packages["com.google.android.youtube"]["rateId"], "1-1-2-3")
        self.assertEqual(packages["com.google.android.apps.photos"]["rateId"], "3-1-2-3")
        self.assertEqual(packages["example.player"]["rateId"], "1-1-2-3")
        self.assertEqual(
            {node.get("package") for node in root.findall("cameraOverride")},
            {"com.oplus.camera", "com.whatsapp"},
        )
        activity = root.find("item[@activity='example.video']")
        self.assertIsNotNone(activity)
        assert activity is not None
        self.assertEqual(activity.get("rateId"), "2-2-2-2")
        self.assertEqual(self.patch(result.stdout).stdout, result.stdout)

    def test_existing_morphe_rule_is_preserved(self) -> None:
        source = STOCK_XML.replace(
            "</refresh_rate_config>",
            '  <item package="app.morphe.android.youtube" rateId="2-2-2-2" />\n'
            "</refresh_rate_config>",
        )
        result = self.patch(source)
        self.assertEqual(result.returncode, 0, result.stderr)
        root = ET.fromstring(result.stdout)
        rules = root.findall("item[@package='app.morphe.android.youtube']")
        self.assertEqual(len(rules), 1)
        self.assertEqual(rules[0].get("rateId"), "2-2-2-2")

    def test_missing_policy_field_rejects_patch(self) -> None:
        result = self.patch(STOCK_XML.replace('maxrefreshsettings="3"', ""))
        self.assertNotEqual(result.returncode, 0)
        self.assertEqual(result.stdout, "")


if __name__ == "__main__":
    unittest.main()
