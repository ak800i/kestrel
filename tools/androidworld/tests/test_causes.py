"""Plan 9B, Task 9: the records of each failure's root cause, their check and their counts."""

from __future__ import annotations

import json

import pytest

import causes


def record(**changes):
  base = {
      'task': 'TaskA', 'instance': 'TaskA_0', 'trial': '1b', 'class': 'safety', 'layer': ':core:safety ContextRules',
      'cause': 'A chooser that opens a file is judged as a share sheet.', 'evidence': 'steps 5-6; evaluator: no drawing',
      'generalCase': 'Opening a downloaded PDF asks which app opens it.', 'reviewed': True,
  }
  base.update(changes)
  return {k: v for k, v in base.items() if v is not None}


def write(path, records):
  path.write_text(''.join(json.dumps(r) + '\n' for r in records), encoding='utf-8')
  return path


@pytest.mark.parametrize('field', ['task', 'instance', 'trial', 'class', 'layer', 'cause', 'evidence', 'generalCase', 'reviewed'])
def test_check_refuses_a_record_without_each_field(tmp_path, field):
  path = write(tmp_path / 'causes.jsonl', [record(), record(**{field: None})])

  problems = causes.check([str(path)])

  assert problems == [f'{path}:2: no {field}']


@pytest.mark.parametrize('field', ['class', 'layer', 'cause', 'generalCase'])
def test_check_refuses_a_blank_field(tmp_path, field):
  path = write(tmp_path / 'causes.jsonl', [record(**{field: '  '})])

  assert causes.check([str(path)]) == [f'{path}:1: no {field}']


def test_check_refuses_an_unknown_class_and_a_reviewed_that_is_no_boolean(tmp_path):
  path = write(tmp_path / 'causes.jsonl', [record(**{'class': 'bad luck'}), record(reviewed='yes')])

  assert causes.check([str(path)]) == [f'{path}:1: unknown class "bad luck"', f'{path}:2: reviewed is not true or false']


def test_check_accepts_every_class_of_decision_19_and_the_tool_gap(tmp_path):
  path = write(tmp_path / 'causes.jsonl', [record(**{'class': name}) for name in causes.CLASSES])

  assert causes.check([str(path)]) == []
  assert set(causes.CLASSES) >= {'perception', 'action', 'planning', 'memory', 'verification', 'limits', 'safety', 'model', 'adapter', 'androidworld', 'tool-gap'}


def test_main_check_exits_1_on_a_problem_and_0_without(tmp_path, capsys):
  good = write(tmp_path / 'good.jsonl', [record()])
  bad = write(tmp_path / 'bad.jsonl', [record(layer=None)])

  assert causes.main(['check', str(good)]) == 0
  assert causes.main(['check', str(good), str(bad)]) == 1
  assert f'{bad}:1: no layer' in capsys.readouterr().out


def test_count_sums_classes_and_causes_across_trials(tmp_path):
  one = 'A chooser that opens a file is judged as a share sheet.'
  two = 'Facts read on a detail screen are lost after going back.'
  first = write(tmp_path / 'b.jsonl', [record(task='A'), record(task='B'), record(task='C', cause=two, **{'class': 'memory'})])
  second = write(tmp_path / 's.jsonl', [record(task='A', trial='strongest'), record(task='C', trial='strongest', cause=two, **{'class': 'memory'})])

  result = causes.count(causes.load([str(first), str(second)]))

  assert result['trials'] == ['1b', 'strongest']
  assert result['classes'] == {'safety': {'1b': 2, 'strongest': 1, 'total': 3}, 'memory': {'1b': 1, 'strongest': 1, 'total': 2}}
  assert result['causes'] == [
      {'cause': one, 'class': 'safety', '1b': 2, 'strongest': 1, 'total': 3, 'tasks': ['A', 'B']},
      {'cause': two, 'class': 'memory', '1b': 1, 'strongest': 1, 'total': 2, 'tasks': ['C']},
  ]


def test_count_refuses_records_that_check_refuses(tmp_path):
  path = write(tmp_path / 'causes.jsonl', [record(cause=None)])

  with pytest.raises(causes.Refused):
    causes.count(causes.load([str(path)]))


def test_a_trial_folder_stands_for_its_causes_file(tmp_path):
  folder = tmp_path / 'androidworld-1b'
  folder.mkdir()
  write(folder / 'causes.jsonl', [record()])

  assert causes.check([str(folder)]) == []
  assert causes.main(['count', str(folder)]) == 0
