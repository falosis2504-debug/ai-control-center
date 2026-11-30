"""Client-side secret masking (defence in depth; the server masks again)."""
import re

_PATTERNS = [re.compile(p) for p in (
    r"sk-ant-[A-Za-z0-9_\-]{10,}", r"sk-(proj-)?[A-Za-z0-9_\-]{20,}", r"gh[pousr]_[A-Za-z0-9]{20,}", r"github_pat_[A-Za-z0-9_]{20,}",
    r"AKIA[0-9A-Z]{16}", r"AIza[0-9A-Za-z_\-]{30,}", r"xox[baprs]-[A-Za-z0-9\-]{10,}",
    r"eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}")]
_KV = re.compile(r"(?i)((?:api[_-]?key|secret|password|passwd|token|authorization)\s*[:=]\s*[\"']?)(?:Bearer\s+)?([^\s\"',;]{6,})")


class SecretMask:
    @staticmethod
    def mask(s):
        if not s:
            return s
        for p in _PATTERNS:
            s = p.sub("[REDACTED]", s)
        return _KV.sub(r"\1[REDACTED]", s)
