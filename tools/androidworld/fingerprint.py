"""The harness fingerprint of a trial (plan 9B, decision 21, R2-5): the SHA-256 of an explicit inventory of immutable
sources and artifacts (`fingerprint-inventory.json`) and of values (the installed packages, the configuration and the
instances' digests). A file that the inventory does not name never enters it, so caches, the runtime, the virtual
environment and generated files leave it unchanged.
"""

from __future__ import annotations

import glob
import hashlib
import json
import os
from importlib import metadata
from typing import Any

HERE = os.path.dirname(os.path.abspath(__file__))
INVENTORY = os.path.join(HERE, 'fingerprint-inventory.json')


def _file(path: str) -> str:
  digest = hashlib.sha256()
  with open(path, 'rb') as f:
    for chunk in iter(lambda: f.read(1 << 20), b''):
      digest.update(chunk)
  return digest.hexdigest()


def _value(value: Any) -> str:
  return hashlib.sha256(json.dumps(value, sort_keys=True).encode('utf-8')).hexdigest()


def installed_packages() -> list[str]:
  """The environment's packages as `pip freeze` names them, sorted."""
  return sorted(f'{d.metadata["Name"].lower()}=={d.version}' for d in metadata.distributions())


def parts(root: str, values: dict[str, Any], inventory: str = INVENTORY) -> dict[str, str]:
  """Each part of the fingerprint by its name: every file that an entry's glob names (relative to [root], sorted), and
  every value of [values] that the inventory names; a named file or value that is missing raises."""
  with open(inventory, encoding='utf-8') as f:
    listed = json.load(f)
  out: dict[str, str] = {}
  for entry in listed['files']:
    matches = sorted(glob.glob(os.path.join(root, entry)))
    if not matches:
      raise FileNotFoundError(f'the fingerprint inventory names {entry}, which matches no file')
    for path in matches:
      out['file:' + os.path.relpath(path, root).replace(os.sep, '/')] = _file(path)
  for name in listed['values']:
    if name not in values:
      raise KeyError(f'the fingerprint inventory names the value {name}, which the run did not give')
    out['value:' + name] = _value(values[name])
  return out


def total(of: dict[str, str]) -> str:
  return _value(of)


def changed(before: dict[str, str], now: dict[str, str]) -> list[str]:
  """The parts that differ between two fingerprints, by name: changed, added or gone."""
  return sorted(name for name in set(before) | set(now) if before.get(name) != now.get(name))
