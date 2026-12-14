"""mitmproxy addon: spoof Family Premium in eKool 7.6.8.

The app reads premium status only from `roles[].mKoolActivated` in the
`POST https://api-v2.ekool.eu/legacy/person` response and stores it in
`appStore.premiumActivated`. This addon flips that flag to true for every role.

Usage (patched APK trusts user CA certificates):

    mitmproxy -s work/mitm_premium.py

Then set the Android device Wi-Fi proxy to the mitmproxy host:8080,
install the mitmproxy CA into user certificates and launch eKool.
"""

from __future__ import annotations

import json

from mitmproxy import http


TARGET_HOST = "api-v2.ekool.eu"
TARGET_PATH = "/legacy/person"


def patch_roles(node: object) -> int:
    changed = 0
    if isinstance(node, dict):
        roles = node.get("roles")
        if isinstance(roles, list):
            for role in roles:
                if isinstance(role, dict) and role.get("mKoolActivated") is False:
                    role["mKoolActivated"] = True
                    changed += 1
                elif isinstance(role, dict) and "mKoolActivated" in role and not role["mKoolActivated"]:
                    role["mKoolActivated"] = True
                    changed += 1
        for value in node.values():
            changed += patch_roles(value)
    elif isinstance(node, list):
        for value in node:
            changed += patch_roles(value)
    return changed


def response(flow: http.HTTPFlow) -> None:
    if flow.request.host != TARGET_HOST:
        return
    if flow.request.path.split("?", 1)[0] != TARGET_PATH:
        return
    if flow.response.status_code != 200:
        return
    try:
        payload = json.loads(flow.response.get_text())
    except (ValueError, UnicodeDecodeError):
        return
    changed = patch_roles(payload)
    if changed:
        body = json.dumps(payload, ensure_ascii=False).encode("utf-8")
        flow.response.set_text(body.decode("utf-8"))
        flow.metadata["premium_spoofed_roles"] = changed
