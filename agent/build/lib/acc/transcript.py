"""Incremental token-usage extraction from Claude Code transcripts (JSONL).
Each assistant message carries message.id + usage; streaming can repeat the same id, so sourceRef = message id
(the server ignores duplicates)."""
import json
import os


def read_usage(path, offset=0, max_bytes=20_000_000):
    records = []
    if not path or not os.path.exists(path):
        return records, offset
    size = os.path.getsize(path)
    if offset > size:          # transcript rewritten (e.g. /clear) -> restart
        offset = 0
    with open(path, "rb") as f:
        f.seek(offset)
        data = f.read(max_bytes)
    # only consume complete lines
    end = data.rfind(b"\n")
    if end < 0:
        return records, offset
    seen = set()
    for raw in data[: end + 1].splitlines():
        try:
            d = json.loads(raw)
        except Exception:
            continue
        m = d.get("message") if d.get("type") == "assistant" else None
        if not isinstance(m, dict) or not isinstance(m.get("usage"), dict) or not m.get("id"):
            continue
        if m["id"] in seen:
            continue
        seen.add(m["id"])
        u = m["usage"]
        records.append({"model": m.get("model"), "inputTokens": int(u.get("input_tokens") or 0),
                        "outputTokens": int(u.get("output_tokens") or 0),
                        "cacheReadTokens": int(u.get("cache_read_input_tokens") or 0),
                        "cacheWriteTokens": int(u.get("cache_creation_input_tokens") or 0),
                        "sourceRef": "claude:" + m["id"], "provenance": "OBSERVED"})
    return records, offset + end + 1
