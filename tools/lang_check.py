#!/usr/bin/env python3
"""Checks the app's translations (android/app/src/main/assets/lang/*.txt) against the code.

The code looks its words up with Lang.t("..."), Lang.f("...", args) and Lang.mark("..."); the
English text is the key. Each file holds entries:

    = English words
    ja 日本語の言葉
    de Deutsche Wörter
    ...

with a line per language (the codes below). \\n is a new line, \\s a space kept at an end.

    python tools/lang_check.py            what is missing or wrong, per language
    python tools/lang_check.py --todo     the English keys with no entry yet (to translate)
    python tools/lang_check.py --unused   entries the code no longer uses
    python tools/lang_check.py --catalog  the mod catalog's words with no entry (shown as written)

The mod catalog's sections, option titles and preset names (assets/atma_options.tsv and
atma_presets.tsv) are keys too, through Lang.catalog: those with an entry are checked like the
code's. Mod names have no entry on purpose and stay as written.
"""
import os
import re
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
JAVA = os.path.join(ROOT, 'android', 'app', 'src', 'main', 'java', 'com', 'ff6recomp')
LANG = os.path.join(ROOT, 'android', 'app', 'src', 'main', 'assets', 'lang')
ASSETS = os.path.dirname(LANG)
CODES = ['ja', 'de', 'fr', 'it', 'es', 'zh-CN', 'zh-TW', 'ko', 'th', 'ru', 'pt-BR']
FORMAT = re.compile(r'%(?:\d+\$)?[-#+ 0,(]*\d*(?:\.\d+)?[a-zA-Z%]')

JAVA_ESCAPES = {'n': '\n', 't': '\t', 'r': '\r', 'b': '\b', 'f': '\f', '0': '\0', '"': '"', "'": "'", '\\': '\\'}


def java_string(body):
    out, i = [], 0
    while i < len(body):
        ch = body[i]
        if ch == '\\':
            n = body[i + 1]
            if n == 'u':
                out.append(chr(int(body[i + 2:i + 6], 16)))
                i += 6
                continue
            out.append(JAVA_ESCAPES.get(n, n))
            i += 2
            continue
        out.append(ch)
        i += 1
    return ''.join(out)


def tokens(src):
    """(kind, start, end, value) for strings, and single characters elsewhere; comments skipped."""
    i, n = 0, len(src)
    while i < n:
        ch = src[i]
        if src.startswith('//', i):
            i = src.find('\n', i)
            i = n if i < 0 else i
        elif src.startswith('/*', i):
            j = src.find('*/', i + 2)
            i = n if j < 0 else j + 2
        elif ch == '"':
            if src.startswith('"""', i):            # a text block: not used for words
                j = src.find('"""', i + 3)
                yield ('text', i, j + 3, None)
                i = j + 3
                continue
            j = i + 1
            while src[j] != '"':
                j += 2 if src[j] == '\\' else 1
            yield ('str', i, j + 1, java_string(src[i + 1:j]))
            i = j + 1
        elif ch == "'":
            j = i + 1
            while src[j] != "'":
                j += 2 if src[j] == '\\' else 1
            yield ('char', i, j + 1, None)
            i = j + 1
        elif ch.isspace():
            i += 1
        else:
            j = i
            while j < n and (src[j].isalnum() or src[j] in '_$.'):
                j += 1
            if j > i:
                yield ('word', i, j, src[i:j])
                i = j
            else:
                yield ('op', i, i + 1, ch)
                i += 1


def chains(src):
    """Strings joined by + into one constant: (start, end, value, before, after) with the tokens
    around it (a + beside it means the words are built at run time)."""
    toks = list(tokens(src))
    k = 0
    while k < len(toks):
        if toks[k][0] != 'str':
            k += 1
            continue
        j, value = k, toks[k][3]
        while j + 2 < len(toks) and toks[j + 1][3] == '+' and toks[j + 2][0] == 'str':
            j += 2
            value += toks[j][3]
        before = toks[k - 1] if k > 0 else None
        before2 = toks[k - 2] if k > 1 else None
        after = toks[j + 1] if j + 1 < len(toks) else None
        yield toks[k][1], toks[j][2], value, before, before2, after
        k = j + 1


CALLS = ('Lang.t', 'Lang.f', 'Lang.mark')


def keyed(src, own=False):
    """The string constants that are keys: a Lang.t/f/mark call's first argument (each branch of a
    ?: in it too). In Lang.java itself, its own t(, f( and mark(. (start, value) each."""
    calls = CALLS + (('t', 'f', 'mark') if own else ())
    toks = list(tokens(src))
    found, stack, k = [], [], 0
    while k < len(toks):
        kind, start, end, value = toks[k]
        if kind == 'op' and value == '(':
            prev = toks[k - 1] if k else None
            stack.append(bool(prev and prev[0] == 'word' and prev[3] in calls))
        elif kind == 'op' and value in '),':
            if value == ')' and stack:
                stack.pop()
            elif value == ',' and stack and stack[-1]:
                stack[-1] = False                  # past the first argument
        elif kind == 'str' and stack and stack[-1]:
            j, text = k, value
            while j + 2 < len(toks) and toks[j + 1][3] == '+' and toks[j + 2][0] == 'str':
                j += 2
                text += toks[j][3]
            after = toks[j + 1][3] if j + 1 < len(toks) else None
            before = toks[k - 1][3] if k else None
            if before in ('(', '?', ':') and after in (')', ',', '?', ':'):
                found.append((start, text))
            k = j + 1
            continue
        k += 1
    return found


def code_keys():
    keys = {}
    for name in sorted(os.listdir(JAVA)):
        if not name.endswith('.java'):
            continue
        src = open(os.path.join(JAVA, name), encoding='utf-8').read()
        for start, value in keyed(src, own=name == 'Lang.java'):
            if name == 'Lang.java':
                continue
            keys.setdefault(value, f'{name}:{src.count(chr(10), 0, start) + 1}')
    return keys


def catalog_words():
    """The mod catalog's words that Lang.catalog may translate: sections and option titles
    (atma_options.tsv columns 1 and 3) and preset names (atma_presets.tsv column 1)."""
    words = {}
    for name, columns in (('atma_options.tsv', (0, 2)), ('atma_presets.tsv', (0,))):
        path = os.path.join(ASSETS, name)
        if not os.path.isfile(path):
            continue
        for n, line in enumerate(open(path, encoding='utf-8'), 1):
            if line.startswith('#') or not line.strip():
                continue
            fields = line.rstrip('\n').split('\t')
            for c in columns:
                if c < len(fields) and fields[c]:
                    words.setdefault(fields[c], f'{name}:{n}')
    return words


def escape(s):
    s = s.replace('\\', '\\\\').replace('\n', '\\n').replace('\t', '\\t')
    if s.endswith(' '):
        s = s[:-1] + '\\s'
    if s.startswith(' '):
        s = '\\s' + s[1:]
    return s


def unescape(s):
    out, i = [], 0
    while i < len(s):
        if s[i] == '\\' and i + 1 < len(s):
            n = s[i + 1]
            out.append('\n' if n == 'n' else ' ' if n == 's' else '\t' if n == 't' else n)
            i += 2
        else:
            out.append(s[i])
            i += 1
    return ''.join(out)


def entries():
    """{english: {code: words}} and the problems in the files' layout."""
    table, problems = {}, []
    if not os.path.isdir(LANG):
        return table, problems
    for name in sorted(os.listdir(LANG)):
        if not name.endswith('.txt'):
            continue
        key = None
        for n, line in enumerate(open(os.path.join(LANG, name), encoding='utf-8'), 1):
            line = line.rstrip('\n')
            if not line.strip() or line.startswith('#'):
                continue
            if line.startswith('= '):
                key = unescape(line[2:])
                if key in table:
                    problems.append(f'{name}:{n}: a second entry for {line[2:]!r}')
                table.setdefault(key, {})
                continue
            code, _, words = line.partition(' ')
            if key is None or code not in CODES:
                problems.append(f'{name}:{n}: not an entry line: {line[:60]!r}')
                continue
            if code in table[key]:
                problems.append(f'{name}:{n}: {code} twice for {escape(key)[:50]!r}')
            table[key][code] = unescape(words)
    return table, problems


def main():
    keys = code_keys()
    catalog = catalog_words()
    table, problems = entries()
    if '--catalog' in sys.argv:
        for k in catalog:
            if k not in table:
                print(f'= {escape(k)}')
        return 0
    for k in catalog:                               # catalog words with an entry are checked too
        if k in table and k not in keys:
            keys[k] = catalog[k]
    if '--todo' in sys.argv:
        for k, where in keys.items():
            if k not in table:
                print(f'= {escape(k)}')
        return 0
    if '--unused' in sys.argv:
        for k in table:
            if k not in keys:
                print(f'= {escape(k)}')
        return 0
    missing = [k for k in keys if k not in table and k not in catalog]
    for k in missing:
        problems.append(f'{keys[k]}: no entry for {escape(k)[:70]!r}')
    for k, langs in table.items():
        if k not in keys:
            continue
        want = sorted(FORMAT.findall(k))
        for code in CODES:
            if code not in langs:
                problems.append(f'{keys[k]}: no {code} for {escape(k)[:60]!r}')
            elif sorted(FORMAT.findall(langs[code])) != want and not (
                    {re.sub(r'^%\d+\$', '%', f) for f in FORMAT.findall(langs[code])} == {re.sub(r'^%\d+\$', '%', f) for f in want}
                    and all(re.match(r'%\d+\$', f) for f in FORMAT.findall(langs[code]) if f != '%%')):
                problems.append(f'{keys[k]}: {code} has {FORMAT.findall(langs[code])}, English {want}: {escape(k)[:50]!r}')
    for p in problems:
        print(p)
    unused = sum(1 for k in table if k not in keys)
    shown = sum(1 for k in catalog if k not in table)
    print(f'{len(keys)} keys in the code and catalog, {len(table)} entries, {len(missing)} missing, {unused} unused, '
          f'{len(problems)} problems; {shown} catalog words shown as written (mod names)')
    return 1 if problems else 0


if __name__ == '__main__':
    sys.exit(main())
