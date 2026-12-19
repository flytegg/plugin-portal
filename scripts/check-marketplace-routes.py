#!/usr/bin/env python3
"""Run on the unshrunk JAR to catch obsolete marketplace clients even when no command calls them."""
import sys
from zipfile import ZipFile

with ZipFile(sys.argv[1]) as jar:
    routes = (b"/v4/resolve", b"/versions/platform/", b"api.polymart.org/v1/getDownloadURL")
    found = set()
    for name in jar.namelist():
        if name.startswith("gg/flyte/pluginportal/") and name.endswith(".class"):
            data = jar.read(name)
            found.update(route for route in routes if route in data)
    if found != {routes[0]}:
        sys.exit(f"Expected only the v4 marketplace resolver, found {sorted(found)}")
