#!/usr/bin/env python3
"""Generate update-service/public/changelog.html from git history.

A release is every commit whose subject is "Release X.Y.Z" (what scripts/release.sh
writes). Its entries are the commits since the previous release that changed the app.

  scripts/changelog.py                  rebuild from history
  scripts/changelog.py --release 1.7.0  also list commits since the last release as 1.7.0,
                                        dated today (release.sh calls this before it deploys)

What appears:
  - Only commits that touch app/src/main.
  - Not commits typed chore:, test:, docs:, ci:, build:, refactor: or style:, and not
    commits whose subject is about tests or checks.
  - The entry text is the commit subject without its type prefix. To word it for
    readers, add a line "Changelog: <text>" to the commit message. "Changelog: skip"
    hides the commit.
  - fix: commits (or subjects starting with "Fix") are listed under Fixed, feat: or
    "Add..." under New, everything else under Improved.

Hand-written notes: scripts/changelog-notes.json maps a version to
{"New": [...], "Improved": [...], "Fixed": [...]}. A version listed there shows those
notes and its commits are ignored. Add an entry before running release.sh to write a
release's notes yourself; leave it out and the commits are used.
"""
from datetime import date
from html import escape
from pathlib import Path
import argparse
import json
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
PUBLIC = ROOT / 'update-service/public'
NOTES = ROOT / 'scripts/changelog-notes.json'
SITE = 'https://android.crosspointreader.com'
RELEASE = re.compile(r'^Release (\d+\.\d+\.\d+)$')
TYPED = re.compile(r'^(\w+)(\([^)]*\))?!?:\s+(.*)$')
HIDDEN_TYPES = {'chore', 'test', 'tests', 'docs', 'ci', 'build', 'refactor', 'style'}
HIDDEN_WORDS = re.compile(r'\btests?\b|\bchecks?\b', re.I)
GROUPS = ('New', 'Improved', 'Fixed')


def git(*args):
    return subprocess.run(('git', '-C', str(ROOT)) + args, check=True, capture_output=True, text=True).stdout


def commits():
    """Oldest first: (hash, date, has_parent, subject, body)."""
    out = git('log', '--reverse', '--first-parent', '--date=short', '--format=%H%x1f%ad%x1f%P%x1f%s%x1f%b%x1e')
    for record in out.split('\x1e'):
        if record.strip():
            sha, day, parents, subject, body = record.strip('\n').split('\x1f')
            yield sha, day, bool(parents), subject.strip(), body.strip()


def touches_app(sha):
    return bool(git('show', '--format=', '--name-only', sha, '--', 'app/src/main').strip())


def entry(sha, has_parent, subject, body):
    """Return (group, text) for a commit, or None when it should not be listed."""
    override = re.search(r'^Changelog:\s*(.+)$', body, re.M | re.I)
    if override and override.group(1).strip().lower() == 'skip':
        return None
    kind, text = '', subject
    typed = TYPED.match(subject)
    if typed and typed.group(1).islower():
        kind, text = typed.group(1), typed.group(3)
    if not override:
        if kind in HIDDEN_TYPES or HIDDEN_WORDS.search(subject) or not touches_app(sha):
            return None
    if not has_parent and not override:
        first = ' '.join(body.split('\n\n')[0].split())
        return 'New', f'First release. {first}' if first else 'First release.'
    if override:
        text = override.group(1).strip()
    text = text[0].upper() + text[1:]
    if not text.endswith(('.', '!', '?')):
        text += '.'
    if kind == 'fix' or re.match(r'fix(es|ed)?\b', text, re.I):
        return 'Fixed', text
    if kind == 'feat' or re.match(r'adds?\b', text, re.I):
        return 'New', text
    return 'Improved', text


def releases(pending=None):
    """Newest first: (version, date, {group: [text]})."""
    found, current = [], []
    for sha, day, has_parent, subject, body in commits():
        match = RELEASE.match(subject)
        if match:
            found.append((match.group(1), day, current))
            current = []
        else:
            item = entry(sha, has_parent, subject, body)
            if item:
                current.append(item)
    if pending and not any(version == pending for version, _, _ in found):
        found.append((pending, date.today().isoformat(), current))
    notes = json.loads(NOTES.read_text()) if NOTES.is_file() else {}
    result = []
    for version, day, items in reversed(found):
        if version in notes:
            unknown = set(notes[version]) - set(GROUPS)
            assert not unknown, f'{NOTES.name}: unknown group {unknown} in {version}'
            grouped = {group: list(notes[version].get(group, [])) for group in GROUPS}
        else:
            grouped = {group: [text for g, text in items if g == group] for group in GROUPS}
        result.append((version, day, grouped))
    return result


def long_date(day):
    parsed = date.fromisoformat(day)
    return f'{parsed.day} {parsed.strftime("%B %Y")}'


def render(items):
    latest = items[0]
    parts = []
    for version, day, grouped in items:
        parts.append(f'    <section id="v{version}" aria-labelledby="v{version}-title">')
        parts.append(f'      <h2 id="v{version}-title">Version {version}</h2>')
        parts.append(f'      <p class="small">Released <time datetime="{day}">{long_date(day)}</time></p>')
        if not any(grouped.values()):
            parts.append('      <p>Maintenance release.</p>')
        for group in GROUPS:
            if grouped[group]:
                parts.append(f'      <h3>{group}</h3>')
                parts.append('      <ul class="features">')
                parts.extend(f'        <li>{escape(text)}</li>' for text in grouped[group])
                parts.append('      </ul>')
        parts.append('    </section>')
    body = '\n'.join(parts)
    return f'''<!doctype html>
<html lang="en">
<head>
  <meta charset="utf-8">
  <meta name="viewport" content="width=device-width, initial-scale=1">
  <meta name="theme-color" content="#ffffff">
  <title>CrossPoint for Android changelog: every release and what changed</title>
  <meta name="description" content="Release history for CrossPoint for Android, the open-source launcher and EPUB reader for E Ink readers. Latest version: {latest[0]}, released {long_date(latest[1])}.">
  <meta property="og:title" content="CrossPoint for Android changelog">
  <meta property="og:description" content="Latest version: {latest[0]}, released {long_date(latest[1])}.">
  <meta property="og:type" content="website">
  <meta property="og:url" content="{SITE}/changelog">
  <link rel="canonical" href="{SITE}/changelog">
  <link rel="icon" href="/assets/mark.svg" type="image/svg+xml">
  <link rel="stylesheet" href="/style.css">
</head>
<body>
<a class="skip" href="#main">Skip to content</a>
<div class="page">
  <main id="main">
    <section class="introduction" aria-labelledby="headline">
      <p class="running-title">CROSSPOINT FOR ANDROID · RELEASE HISTORY</p>
      <h1 id="headline">Changelog</h1>
      <p>Every release of CrossPoint for Android, newest first. The latest version is {latest[0]}, released <time datetime="{latest[1]}">{long_date(latest[1])}</time>. The app updates itself, or you can <a href="/crosspoint.apk" download="crosspoint.apk">download the current APK</a>.</p>
      <p class="small"><a href="/">About CrossPoint for Android</a></p>
    </section>
{body}
  </main>
  <footer><span>CrossPoint for Android</span><div><a href="https://github.com/crosspoint-reader/crosspoint-launcher">Source code</a><a href="https://crosspointreader.com">CrossPoint</a></div></footer>
</div>
</body>
</html>
<!-- Generated by scripts/changelog.py from git history. Do not edit by hand. -->
'''


def update_sitemap(day):
    path = PUBLIC / 'sitemap.xml'
    if not path.is_file():
        return
    text = path.read_text()
    block = f'  <url>\n    <loc>{SITE}/changelog</loc>\n    <lastmod>{day}</lastmod>\n  </url>\n'
    pattern = re.compile(r'  <url>\s*<loc>' + re.escape(SITE) + r'/changelog</loc>.*?</url>\n', re.S)
    text = pattern.sub(block, text) if pattern.search(text) else text.replace('</urlset>', block + '</urlset>')
    path.write_text(text)


def main():
    parser = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    parser.add_argument('--release', metavar='VERSION', help='list commits since the last release as this version, dated today')
    args = parser.parse_args()
    items = releases(args.release)
    if not items:
        raise SystemExit('No "Release X.Y.Z" commits found.')
    (PUBLIC / 'changelog.html').write_text(render(items))
    update_sitemap(items[0][1])
    print(f'Wrote changelog.html: {len(items)} releases, latest {items[0][0]} ({items[0][1]}).')


if __name__ == '__main__':
    main()
