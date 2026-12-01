#!/usr/bin/env python3
"""Resolve the next Android CI catalog scrub action from a fresh hierarchy."""
import re
import sys
from xml.etree import ElementTree as ET


def bounds(node):
    match = re.fullmatch(r'\[(\d+),(\d+)\]\[(\d+),(\d+)\]', node.get('bounds', ''))
    if match:
        left, top, right, bottom = map(int, match.groups())
        if right > left and bottom > top:
            return left, top, right, bottom
    return None


def timeline_action(root):
    nodes = list(root.iter('node'))
    # This is Android's one-time immersive navigation tutorial, not an app
    # dialog. If present, never swipe through it or tap unrelated dialogs.
    if any(node.get('resource-id') == 'android:id/immersive_cling_title' for node in nodes):
        for node in nodes:
            if node.get('resource-id') == 'android:id/ok' and (rect := bounds(node)):
                left, top, right, bottom = rect
                return 'dismiss', (left + right) // 2, (top + bottom) // 2
        return None
    for node in nodes:
        if (node.get('resource-id', '').endswith('catalog-player-timeline')
                or 'Playback timeline' in node.get('content-desc', '')) and (rect := bounds(node)):
            left, top, right, bottom = rect
            width = right - left
            return 'scrub', left + int(width * .20), left + int(width * .78), (top + bottom) // 2
    return None


if __name__ == '__main__':
    action = timeline_action(ET.parse(sys.argv[1]).getroot())
    if action is None:
        sys.exit(1)
    print(*action)
