import json
import struct
import tempfile
import unittest
import zlib
from pathlib import Path

import store_screenshots as t

XML = """<?xml version='1.0' encoding='UTF-8'?><hierarchy rotation="0">
<node text="Save" content-desc="" resource-id="" class="android.widget.Button" bounds="[100,200][300,260]"/>
<node text="" content-desc="Add" resource-id="x:id/fab" class="android.view.View" bounds="[900,1700][1000,1800]"/>
<node text="Title" content-desc="" resource-id="" class="android.widget.EditText" bounds="[0,0][10,10]"/>
<node text="Title" content-desc="" resource-id="" class="android.widget.TextView" bounds="[0,20][10,30]"/>
</hierarchy>"""


def png(path, w, h):
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))
    Path(path).write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)))


class Tests(unittest.TestCase):
    def test_selectors(self):
        nodes = t.parse_nodes(XML)
        self.assertEqual(t.center(t.find_node(nodes, {"text": "Save"})), (200, 230))
        self.assertEqual(t.center(t.find_node(nodes, {"desc": "Add"})), (950, 1750))
        self.assertEqual(t.find_node(nodes, {"id": "fab"})["desc"], "Add")
        self.assertEqual(t.find_node(nodes, {"text": "Title", "index": 1})["class"], "android.widget.TextView")
        self.assertIsNone(t.find_node(nodes, {"text": "Nope"}))
        self.assertEqual(t.center(t.find_node(nodes, {"text_or_desc": "Add"})), (950, 1750))
        self.assertEqual(t.center(t.find_node(nodes, {"text_or_desc": "Save"})), (200, 230))
        self.assertIsNotNone(t.find_node(nodes, {"text_contains": "sav"}))

    def test_validate_config(self):
        ok = {"package": "p", "flow": [{"action": "screenshot", "name": "a"}]}
        self.assertEqual(t.validate_config(ok), [])
        self.assertEqual(len(t.validate_config({"package": "p", "flow": [{"action": "night_mode"}]})), 1)
        self.assertEqual(t.validate_config({"package": "p", "flow": [{"action": "night_mode", "enabled": True}]}), [])
        bad = {"flow": [{"action": "tap"}, {"action": "bogus"}, {"action": "screenshot", "name": "a b"}]}
        self.assertEqual(len(t.validate_config(bad)), 4)
        dup = {"package": "p", "flow": [{"action": "screenshot", "name": "a"}] * 2}
        self.assertEqual(len(t.validate_config(dup)), 1)

    def test_step_profile_filter(self):
        cfg = {"package": "p", "profiles": [{"name": "phone"}, {"name": "tablet"}],
               "flow": [{"action": "screenshot", "name": "a", "profiles": ["phone"]}]}
        self.assertEqual(t.validate_config(cfg), [])
        cfg["flow"][0]["profiles"] = ["watch"]
        self.assertEqual(len(t.validate_config(cfg)), 1)
        r = t.Runner(t.Adb(dry_run=True), {"package": "p"}, Path("/nonexistent"), True, "tablet")
        r.step({"action": "screenshot", "name": "a", "profiles": ["phone"]})
        self.assertEqual(r.shots, [])
        r.profile_name = "phone"
        r.step({"action": "screenshot", "name": "a", "profiles": ["phone"]})
        self.assertEqual(len(r.shots), 1)

    def test_shipped_flow_is_valid(self):
        cfg = json.loads((t.HERE / "flows/default.json").read_text())
        self.assertEqual(t.validate_config(cfg), [])

    def test_screenshot_rules(self):
        with tempfile.TemporaryDirectory() as d:
            for name, size, bad in [("a", (1080, 1920), False), ("b", (300, 600), True),
                                    ("c", (1080, 2400), True), ("d", (1080, 2160), False),
                                    ("e", (1000, 2500), True), ("f", (1080, 4000), True)]:
                p = Path(d) / f"{name}.png"
                png(p, *size)
                self.assertEqual(bool(t.check_screenshot(p)[1]), bad, (name, size))

    def test_image_size_png(self):
        with tempfile.TemporaryDirectory() as d:
            p = Path(d) / "x.png"
            png(p, 512, 512)
            self.assertEqual(t.image_size(p), (512, 512))

    def test_dry_run_issues_no_device_calls(self):
        self.assertEqual(t.main(["run", str(t.HERE / "flows/default.json"), "--dry-run"]), 0)


if __name__ == "__main__":
    unittest.main()
