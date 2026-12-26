"""AndroidWorld's accessibility forwarder, verified, not trusted (plan 9B, decisions 13 and 27, B4F).

`record` downloads the forwarder once from android_env's URL, records its SHA-256 and size in the `forwarder` section of
`app-data.lock.json` (refused when that section exists) and installs it from the recorded file. Afterwards `install`
installs only the locked file, downloaded again from the lock's URL into a fresh checkout's cache, and `check` compares the installed APK's SHA-256 with the lock; a difference raises
`RunAbort`, so that no result after the last matching check is taken.
"""

from __future__ import annotations

import hashlib
import json
import os
import subprocess
import urllib.request
from typing import Any

import lifecycle

HERE = os.path.dirname(os.path.abspath(__file__))
LOCK = os.path.join(HERE, 'app-data.lock.json')
TOOLCHAIN = os.path.join(HERE, 'toolchain.json')
CACHE = os.path.join(HERE, '.cache', 'downloads')
PACKAGE = 'com.google.androidenv.accessibilityforwarder'


def sha256(path: str) -> str:
  digest = hashlib.sha256()
  with open(path, 'rb') as f:
    for chunk in iter(lambda: f.read(1 << 20), b''):
      digest.update(chunk)
  return digest.hexdigest()


def read_lock(path: str = LOCK) -> dict[str, Any]:
  if not os.path.exists(path):
    return {}
  with open(path, encoding='utf-8') as f:
    return json.load(f)


def write_lock(lock: dict[str, Any], path: str = LOCK) -> None:
  with open(path, 'w', encoding='utf-8', newline='\n') as f:
    json.dump(lock, f, indent=2, sort_keys=True)
    f.write('\n')


class Adb:
  """adb of one device, the Windows SDK's, whose server owns the devices (decision 22)."""

  def __init__(self, adb: str, serial: str):
    self._adb = adb
    self.serial = serial

  def run(self, *args: str, timeout: float = 120) -> str:
    done = subprocess.run([self._adb, '-s', self.serial, *args], capture_output=True, text=True, timeout=timeout, check=False)
    if done.returncode != 0:
      raise RuntimeError(f'adb {" ".join(args[:2])} failed on {self.serial}: {done.stderr.strip()}')
    return done.stdout

  def capture(self, *args: str, timeout: float = 120) -> bytes:
    """The bytes that adb writes for [args], such as `exec-out screencap -p`."""
    done = subprocess.run([self._adb, '-s', self.serial, *args], capture_output=True, timeout=timeout, check=False)
    if done.returncode != 0:
      raise RuntimeError(f'adb {" ".join(args[:2])} failed on {self.serial}: {done.stderr.decode(errors="replace").strip()}')
    return done.stdout

  def installed_hash(self, package: str) -> str | None:
    paths = [line.removeprefix('package:').strip() for line in self.run('shell', 'pm', 'path', package).splitlines() if line.startswith('package:')]
    base = [p for p in paths if p.endswith('base.apk')]
    if not base:
      return None
    return self.run('shell', 'sha256sum', base[0]).split()[0]


def _download(url: str, target: str) -> None:
  os.makedirs(os.path.dirname(target), exist_ok=True)
  partial = target + '.partial'
  with urllib.request.urlopen(url, timeout=120) as response, open(partial, 'wb') as f:
    while chunk := response.read(1 << 20):
      f.write(chunk)
  os.replace(partial, target)


def _file() -> str:
  with open(TOOLCHAIN, encoding='utf-8') as f:
    entry = json.load(f)['forwarder']
  return os.path.join(CACHE, entry['file'])


def record(adb: Adb, lock_path: str = LOCK) -> dict[str, Any]:
  """B4F: the forwarder's first download, its record in the lock, and its install from the recorded file."""
  lock = read_lock(lock_path)
  if 'forwarder' in lock:
    raise RuntimeError(f'{lock_path} already records the forwarder; it is recorded once (plan 9B, decision 27, B4F).')
  with open(TOOLCHAIN, encoding='utf-8') as f:
    url = json.load(f)['forwarder']['url']
  target = _file()
  _download(url, target)
  lock['forwarder'] = {'file': os.path.basename(target), 'url': url, 'sha256': sha256(target), 'size': os.path.getsize(target)}
  write_lock(lock, lock_path)
  install(adb, lock_path)
  return lock['forwarder']


def install(adb: Adb, lock_path: str = LOCK) -> str:
  """Installs the locked forwarder, downloaded from the lock's URL into the cache when a fresh checkout has none, and
  refuses a file that is not the locked one, which it deletes before anything is installed; its hash."""
  locked = read_lock(lock_path).get('forwarder')
  if locked is None:
    raise RuntimeError(f'{lock_path} records no forwarder; run scripts\\androidworld.ps1 -Command forwarder -Record first (plan 9B, decision 27, B4F).')
  target = os.path.join(CACHE, locked['file'])
  if not os.path.exists(target):
    os.makedirs(CACHE, exist_ok=True)
    _download(locked['url'], target)
  if sha256(target) != locked['sha256'] or os.path.getsize(target) != locked['size']:
    os.remove(target)
    raise lifecycle.RunAbort(f'the forwarder {target} is not the one that the lock records, so it was deleted and not installed (plan 9B, decision 13).')
  adb.run('install', '-r', '-g', target, timeout=300)
  return check(adb, lock_path)


def check(adb: Adb, lock_path: str = LOCK) -> str:
  """The installed forwarder's SHA-256, which must be the lock's; any difference raises `RunAbort` (decision 13)."""
  locked = read_lock(lock_path).get('forwarder')
  installed = adb.installed_hash(PACKAGE)
  if locked is None or installed != locked['sha256']:
    raise lifecycle.RunAbort(f'the installed forwarder ({installed}) is not the locked one ({locked and locked["sha256"]}) (plan 9B, decision 13).')
  return installed


def main(argv: list[str]) -> int:
  import argparse
  parser = argparse.ArgumentParser(description="AndroidWorld's accessibility forwarder, verified (plan 9B, B4F).")
  parser.add_argument('action', choices=('record', 'install', 'check'))
  parser.add_argument('--adb_path', required=True)
  parser.add_argument('--serial', required=True)
  args = parser.parse_args(argv)
  adb = Adb(args.adb_path, args.serial)
  try:
    if args.action == 'record':
      print(json.dumps(record(adb), sort_keys=True))
    elif args.action == 'install':
      print(f'forwarder={install(adb)}')
    else:
      print(f'forwarder={check(adb)}')
  except lifecycle.RunAbort as e:
    print(f'ABORT: {e}')
    return 21
  except RuntimeError as e:
    print(f'REFUSED: {e}')
    return 2
  return 0


if __name__ == '__main__':
  import sys
  sys.exit(main(sys.argv[1:]))
