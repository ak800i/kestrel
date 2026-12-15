import tempfile
import unittest
from pathlib import Path

from cgroup_limits import limits


class CgroupLimitsTest(unittest.TestCase):
    def test_reads_process_and_ancestor_limits_without_requiring_files_at_root(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            job = root / "jobs" / "active"
            job.mkdir(parents=True)
            (job / "cpu.max").write_text("max 100000\n")
            (job.parent / "memory.max").write_text("1024000\n")
            self.assertEqual(list(limits(root, "/jobs/active")), [
                "/jobs/active/cpu.max=max 100000", "/jobs/memory.max=1024000",
            ])
            self.assertEqual(list(limits(root, "/")), ["No CPU or memory limit file exposed for this cgroup."])
