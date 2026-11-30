"""Join adjacent ASR fragments into bounded, single-speaker editing/cleanup units."""


def group_turns(utterances, *, single_speaker=False, max_gap_ms=1500, max_span_ms=60000, max_chars=4000):
    grouped = []
    for original in utterances:
        utterance = dict(original)
        previous = grouped[-1] if grouped else None
        same_speaker = bool(previous and previous.get("speakerId") == utterance.get("speakerId")
                            and (single_speaker or utterance.get("speakerId") is not None))
        if (same_speaker and previous["startMs"] <= utterance["startMs"]
                and -250 <= utterance["startMs"] - previous["endMs"] <= max_gap_ms
                and max(previous["endMs"], utterance["endMs"]) - previous["startMs"] <= max_span_ms
                and len(previous["text"]) + len(utterance["text"]) + 1 <= max_chars):
            previous["text"] = previous["text"].rstrip() + " " + utterance["text"].lstrip()
            previous["endMs"] = max(previous["endMs"], utterance["endMs"])
        else:
            grouped.append(utterance)
    return grouped
