"""Logical turn boundaries, independent of any particular speech or cleanup model."""
from autominutes.turns import group_turns


def utterance(identifier, start, end, speaker=None, text="text"):
    return {"id": identifier, "startMs": start, "endMs": end, "speakerId": speaker, "text": text}


def test_grouping_preserves_source_interval_and_first_id_and_leaves_inputs_unchanged():
    fragments = [utterance("a", 0, 400, "one", "let's meet tomorrow."),
                 utterance("b", 450, 1000, "one", "wait, this Friday.")]
    grouped = group_turns(fragments)
    assert grouped == [utterance("a", 0, 1000, "one", "let's meet tomorrow. wait, this Friday.")]
    assert fragments[0]["text"] == "let's meet tomorrow."


def test_grouping_never_crosses_speakers_unknown_meeting_identity_or_meaningful_gaps():
    assert len(group_turns([utterance("a", 0, 400, "one"), utterance("b", 450, 900, "two")])) == 2
    assert len(group_turns([utterance("a", 0, 400), utterance("b", 450, 900)])) == 2
    assert len(group_turns([utterance("a", 0, 400), utterance("b", 2400, 2900)], single_speaker=True)) == 2


def test_grouping_bounds_long_monologues_in_time_and_text_size():
    fragments = [utterance("a", 0, 400, "one", "abc"), utterance("b", 450, 900, "one", "def")]
    assert len(group_turns(fragments, max_span_ms=700)) == 2
    assert len(group_turns(fragments, max_chars=5)) == 2
    assert len(group_turns([utterance("a", 0, 400), utterance("b", 450, 900)], single_speaker=True)) == 1
