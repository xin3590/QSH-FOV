#!/usr/bin/env python3
import sys
import zipfile


def main():
    if len(sys.argv) != 7:
        print("usage: repack.py base.apk classes.dex qsh_fovd common.js panel.html out.apk")
        return 2
    base, dex_path, probe_path, common_path, panel_path, out_path = sys.argv[1:]
    dex = open(dex_path, "rb").read()
    probe = open(probe_path, "rb").read()
    common = open(common_path, "rb").read()
    panel = open(panel_path, "rb").read()

    with zipfile.ZipFile(base, "r") as zin, zipfile.ZipFile(out_path, "w") as zout:
        for it in zin.infolist():
            name = it.filename
            if name.startswith("META-INF/"):
                continue
            if name == "classes.dex":
                data = dex
            elif name == "assets/qsh_fovd":
                data = probe
            elif name == "assets/common.js":
                data = common
            elif name == "assets/panel.html":
                data = panel
            else:
                data = zin.read(name)
            zi = zipfile.ZipInfo(name, date_time=it.date_time)
            zi.compress_type = it.compress_type
            zi.external_attr = it.external_attr
            zi.create_system = it.create_system
            zout.writestr(zi, data)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
