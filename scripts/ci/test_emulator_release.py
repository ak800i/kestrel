import hashlib
import io
import unittest
from xml.etree import ElementTree

from emulator_release import stable_archives, verified_sha256


class EmulatorReleaseTest(unittest.TestCase):
    def test_selects_latest_stable_complete_archives_for_both_hosts(self):
        def package(major, channel, preview=False, windows=True):
            archives = "".join(
                f"<archive><host-os>{host}</host-os><complete>"
                f"<url>emulator-{host}_x64-123.zip</url><checksum>{'a' * 40}</checksum>"
                "</complete></archive>"
                for host in (["linux", "windows"] if windows else ["linux"])
            )
            return (f'<remotePackage path="emulator"><channelRef ref="channel-{channel}"/>'
                    f"<revision><major>{major}</major><minor>2</minor><micro>1</micro>"
                    f"{'<preview>1</preview>' if preview else ''}</revision>"
                    f"<archives>{archives}</archives></remotePackage>")

        stable = package(42, 0)
        document = ElementTree.fromstring(
            "<repo>" + package(41, 0) + package(43, 1) + package(44, 0, preview=True) + stable + "</repo>"
        )
        revision, archives = stable_archives(document)
        self.assertEqual(revision, "42.2.1")
        self.assertEqual(archives["linux"], ("emulator-linux_x64-123.zip", "a" * 40))
        self.assertEqual(archives["windows"][0], "emulator-windows_x64-123.zip")
        with self.assertRaisesRegex(ValueError, "windows"):
            stable_archives(ElementTree.fromstring("<repo>" + stable + package(43, 0, windows=False) + "</repo>"))

    def test_digest_for_a_future_pin_must_match_the_publishers_manifest_first(self):
        data = b"official archive"
        published = hashlib.sha1(data).hexdigest()
        self.assertEqual(verified_sha256(io.BytesIO(data), published), hashlib.sha256(data).hexdigest())
        with self.assertRaisesRegex(ValueError, "checksum"):
            verified_sha256(io.BytesIO(data + b"!"), published)
