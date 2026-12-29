#!/usr/bin/env python3
"""Exercise backup failure guards with fake Docker and disposable deploy-only files."""

import contextlib
import hashlib
import io
import json
import os
import sys
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


DEPLOY = Path(__file__).resolve().parents[1]


class BackupSafety(unittest.TestCase):
    def setUp(self):
        output = DEPLOY / "validation-output"
        output.mkdir(mode=0o700, exist_ok=True)
        self.temporary = tempfile.TemporaryDirectory(prefix="backup-test-", dir=output)
        self.root = Path(self.temporary.name)
        self.namespace = {"__file__": str(DEPLOY / "scripts/backup.py"), "__name__": "backup_under_test"}
        exec(compile((DEPLOY / "scripts/backup.py").read_text(), self.namespace["__file__"], "exec"), self.namespace)
        self.calls = []
        self.status = "exited"
        self.content = "complete"
        self.old_mask = os.umask(0o077)
        self.namespace["DEPLOY"] = self.root
        self.namespace["docker"] = self.fake_docker

    def tearDown(self):
        os.umask(self.old_mask)
        self.temporary.cleanup()

    def fake_docker(self, *args):
        self.calls.append(args)
        if args[0] == "compose":
            return "test-container"
        if args[0] == "inspect":
            return json.dumps([{"Id": "test-container", "Image": "test-image", "State": {"Status": self.status},
                                "Config": {"Labels": {"com.docker.compose.project": "smart-talkie",
                                                      "com.docker.compose.service": "talkie"}}}])
        if args[0] == "cp":
            target = Path(args[-1])
            if self.content == "complete":
                (target / "talkie.db").write_bytes(b"offline-fixture-not-a-real-database")
                (target / "talkie.db-wal").write_bytes(b"offline-wal-fixture")
            elif self.content == "symlink":
                (target / "unexpected-link").symlink_to("missing")
            return ""
        raise AssertionError("Unexpected Docker operation: " + args[0])

    def invoke(self, execute=True):
        with patch.object(sys, "argv", ["backup.py"] + (["--execute"] if execute else [])), contextlib.redirect_stdout(io.StringIO()):
            return self.namespace["main"]()

    def test_dry_run_never_calls_docker_or_creates_backup(self):
        self.assertEqual(self.invoke(False), 0)
        self.assertEqual(self.calls, [])
        self.assertFalse((self.root / "backups").exists())

    def test_running_container_refused_before_copy(self):
        self.status = "running"
        with self.assertRaisesRegex(RuntimeError, "already be stopped"):
            self.invoke()
        self.assertFalse(any(args[0] == "cp" for args in self.calls))
        self.assertFalse((self.root / "backups").exists())

    def test_complete_export_includes_wal_and_hashes(self):
        self.assertEqual(self.invoke(), 0)
        backups = list((self.root / "backups").iterdir())
        self.assertEqual(len(backups), 1)
        self.assertFalse(backups[0].name.endswith(".partial"))
        manifest = json.loads((backups[0] / "manifest.json").read_text())["sha256"]
        self.assertEqual(set(manifest), {"talkie.db", "talkie.db-wal"})
        for name, digest in manifest.items():
            file = backups[0] / "data" / name
            self.assertEqual(hashlib.sha256(file.read_bytes()).hexdigest(), digest)
            self.assertEqual(file.stat().st_mode & 0o777, 0o600)
        self.assertTrue(all(args[0] in ("compose", "inspect", "cp") for args in self.calls))

    def test_empty_export_remains_incomplete(self):
        self.content = "empty"
        with self.assertRaisesRegex(RuntimeError, "Empty /data"):
            self.invoke()
        self.assertTrue(all(item.name.endswith(".partial") for item in (self.root / "backups").iterdir()))

    def test_symlink_export_refused(self):
        self.content = "symlink"
        with self.assertRaisesRegex(RuntimeError, "Symlink"):
            self.invoke()


if __name__ == "__main__":
    unittest.main(verbosity=2)
