"""A trial's concrete task instances (plan 9B, decision 21 and R2-5): persisted before the first task, restored on every
resume without `create_suite`, and digested for comparisons across trials with the declared nonces masked.

A nonce is a parameter that AndroidWorld derives from the clock or another source that the seed does not fix, such as
`MarkorCreateFolder`'s folder name with the time to the second. `nonces.json` declares each (task, parameter path, kind
and the pattern that a value must match); `find_nonces` lists the parameters that differ between two suites created in
two processes, which is how the file is written and checked.
"""

from __future__ import annotations

import gzip
import hashlib
import json
import os
import pickle
import re
from typing import Any

from android_world import registry
from android_world import registry
from android_world import suite_utils

PICKLE = 'instances.pkl.gz'
JSON = 'instances.json'
NONCES = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'nonces.json')
MASK = '<nonce>'


def _plain(value: Any) -> Any:
  """[value] as JSON can hold it: containers kept, everything else by its text."""
  if isinstance(value, dict):
    return {str(k): _plain(v) for k, v in value.items()}
  if isinstance(value, (list, tuple)):
    return [_plain(v) for v in value]
  if isinstance(value, (str, int, float, bool)) or value is None:
    return value
  if hasattr(value, 'tobytes') and hasattr(value, 'mode') and hasattr(value, 'size'):
    # An image (the receipt tasks' PIL images) by its content, not by its object's address.
    return f'image:{value.mode}:{value.size[0]}x{value.size[1]}:{hashlib.sha256(value.tobytes()).hexdigest()}'
  return repr(value)


def params(instance: Any) -> dict[str, Any]:
  return _plain(instance.params)


def read_nonces(path: str = NONCES) -> list[dict[str, str]]:
  with open(path, encoding='utf-8') as f:
    return json.load(f)['nonces']


def _get(tree: Any, path: str) -> Any:
  for part in path.split('.'):
    tree = tree[int(part)] if isinstance(tree, list) else tree[part]
  return tree


def _set(tree: Any, path: str, value: Any) -> None:
  parts = path.split('.')
  for part in parts[:-1]:
    tree = tree[int(part)] if isinstance(tree, list) else tree[part]
  last = parts[-1]
  if isinstance(tree, list):
    tree[int(last)] = value
  else:
    tree[last] = value


def digest(task: str, values: dict[str, Any], nonces: list[dict[str, str]]) -> tuple[str, dict[str, Any]]:
  """The digest of an instance's parameters with its declared nonces masked, and the nonces' actual values; a nonce whose
  value does not have its declared pattern raises."""
  masked = json.loads(json.dumps(values))
  actual: dict[str, Any] = {}
  for nonce in nonces:
    if nonce['task'] != task:
      continue
    value = _get(masked, nonce['path'])
    if not re.fullmatch(nonce['pattern'], str(value)):
      raise ValueError(f'the nonce {task}:{nonce["path"]} has the value {value!r}, not of its declared form {nonce["pattern"]}')
    actual[nonce['path']] = value
    _set(masked, nonce['path'], MASK + nonce['kind'])
  text = json.dumps({'task': task, 'params': masked}, sort_keys=True)
  return hashlib.sha256(text.encode('utf-8')).hexdigest(), actual


def persist(suite: suite_utils.Suite, folder: str, nonces: list[dict[str, str]]) -> list[dict[str, Any]]:
  """Writes the suite's instances (`instances.pkl.gz`, each task's name and its instances' state as created, pickled, and
  `instances.json`, their JSON form with each digest and the nonces' values) before the first task; returns the JSON
  form. A task's class is AndroidWorld's registry's, found again by the task's name, because some classes are made at
  import and cannot be pickled; an instance's state is kept whole, because some tasks take parameters out at creation."""
  with gzip.open(os.path.join(folder, PICKLE), 'wb') as f:
    pickle.dump([(name, [vars(instance) for instance in tasks]) for name, tasks in suite.items()], f)
  listed = []
  for name, instances in suite.items():
    for i, instance in enumerate(instances):
      values = params(instance)
      digested, actual = digest(name, values, nonces)
      listed.append({'task': name, 'instance': i, 'class': type(instance).__name__, 'params': values, 'digest': digested, 'nonces': actual})
  with open(os.path.join(folder, JSON), 'w', encoding='utf-8', newline='\n') as f:
    json.dump({'instances': listed}, f, indent=1, sort_keys=True)
    f.write('\n')
  return listed


def restore(folder: str, family: str = registry.TaskRegistry.ANDROID_WORLD_FAMILY) -> suite_utils.Suite:
  """The suite as `persist` wrote it, for every resume: each instance of its registry's class with its persisted state,
  so that `create_suite` is never called again."""
  with gzip.open(os.path.join(folder, PICKLE), 'rb') as f:
    persisted = pickle.load(f)
  tasks = registry.TaskRegistry().get_registry(family)
  suite = suite_utils.Suite()
  for name, states in persisted:
    restored = []
    for state in states:
      instance = tasks[name].__new__(tasks[name])
      vars(instance).update(state)
      restored.append(instance)
    suite[name] = restored
  suite.suite_family = family
  return suite


def listed(folder: str) -> list[dict[str, Any]]:
  with open(os.path.join(folder, JSON), encoding='utf-8') as f:
    return json.load(f)['instances']


def find_nonces(first: list[dict[str, Any]], second: list[dict[str, Any]]) -> list[tuple[str, str]]:
  """The (task, parameter path) pairs whose values differ between two suites' JSON forms."""
  def leaves(tree: Any, prefix: str = '') -> dict[str, Any]:
    if isinstance(tree, dict):
      out = {}
      for k, v in tree.items():
        out |= leaves(v, f'{prefix}{k}.')
      return out
    if isinstance(tree, list):
      out = {}
      for i, v in enumerate(tree):
        out |= leaves(v, f'{prefix}{i}.')
      return out
    return {prefix[:-1]: tree}

  differing = []
  for a, b in zip(first, second, strict=True):
    if a['task'] != b['task']:
      raise ValueError(f'the suites differ in their order: {a["task"]} and {b["task"]}')
    la, lb = leaves(a['params']), leaves(b['params'])
    for path in sorted(set(la) | set(lb)):
      if la.get(path) != lb.get(path):
        differing.append((a['task'], path))
  return differing
