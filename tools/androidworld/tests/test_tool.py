"""The bridge to `:tools:eval` (plan 9B, Task 6): its command keeps the environment that the tool needs."""

from __future__ import annotations

import json
import sys

import kestrel_tool


def test_the_tool_gets_its_environment_after_android_env_deleted_it(tmp_path, monkeypatch):
  # android_env's AdbController deletes ANDROID_HOME from the runner's own environment (adb_controller.py), and
  # :tools:eval refuses to run without it.
  monkeypatch.setenv('KESTREL_EVAL_COMMAND', json.dumps({
      'command': [sys.executable, '-c', 'import os; print(os.environ.get("ANDROID_HOME"))'],
      'folder': str(tmp_path),
      'environment': {'ANDROID_HOME': 'D:\\sdk'},
  }))
  bridge = kestrel_tool.ProcessBridge.from_environment()
  monkeypatch.delenv('ANDROID_HOME', raising=False)
  lines = []

  assert bridge.run([], lines.append) == 0

  assert lines == ['D:\\sdk']
