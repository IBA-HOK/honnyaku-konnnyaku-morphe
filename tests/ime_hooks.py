"""Verify IME call sites, not calls made inside TranslateBar itself."""
import re


def check_hooks(lines, owner):
    expected = {
        'onStartInputView': 'onStartInput',
        'onWindowShown': 'show',
        'onWindowHidden': 'hide',
        'onFinishInputView': 'hide',
        'onFinishInput': 'onFinishInput',
        'onComputeInsets': 'onInsets',
    }
    remaining = expected.copy()
    in_owner = False
    method = None
    for line in lines:
        if 'Class descriptor' in line:
            in_owner = f"'{owner}'" in line
            method = None
        elif in_owner:
            match = re.match(r"\s*name\s+: '([^']+)'", line)
            if match:
                method = match[1]
            elif method in remaining and 'invoke-static' in line and (
                    f'Ljp/hkm/bridge/TranslateBar;.{remaining[method]}:' in line):
                if method == 'onStartInputView':
                    assert 'invoke-static/range' in line and line.split()[1] == '7703', line
                    assert 'InputMethodService;Landroid/view/inputmethod/EditorInfo;Z)V' in line, line
                del remaining[method]
    assert not remaining, (owner, remaining)
