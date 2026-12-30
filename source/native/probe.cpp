// QSH wide-angle detector for 和平精英 1.39.13
// Replaces assets/qsh_fovd in the APK.
// Keeps the existing qsh_fov.cfg protocol: "mode fov gmin gmax".
// mode & 1 -> original global FOV write
// mode & 2 -> detection log (appends found camera/FOV candidates)
#include <algorithm>
#include <cerrno>
#include <cmath>
#include <cstdarg>
#include <cstdint>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <dirent.h>
#include <fcntl.h>
#include <string>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>
#include <vector>

using std::string;
using std::vector;

static const uint64_t KFOV_ROOT = 0xBA6A40ULL;
static const uint64_t KPLAYER_ROOT = 0xBD8200ULL;
static const uint64_t PAWN_SCAN_SIZE = 0x6000ULL;

static const char* CFG_PATHS[] = {
    "/storage/emulated/0/Android/data/com.qsh.fov/files/qsh_fov.cfg",
    "/data/user/0/com.qsh.fov/files/qsh_fov.cfg",
    "/data/local/tmp/qsh_fov.cfg",
};
static const char* LOG_PATHS[] = {
    "/storage/emulated/0/Android/data/com.qsh.fov/files/qsh_fov_detect.csv",
    "/data/user/0/com.qsh.fov/files/qsh_fov_detect.csv",
    "/data/local/tmp/qsh_fov_detect.csv",
};
static const char* INFO_PATHS[] = {
    "/storage/emulated/0/Android/data/com.qsh.fov/files/qsh_fovd_info",
    "/data/user/0/com.qsh.fov/files/qsh_fovd_info",
    "/data/local/tmp/qsh_fovd_info",
};
static const char* GAME_PREFIXES[] = {
    "com.tencent.tmgp.pubg", "com.tencent.ig", "com.pubg.krmobile",
};

static bool starts_with(const string& s, const char* p) {
    const size_t n = std::strlen(p);
    return s.size() >= n && s.compare(0, n, p) == 0;
}

static bool read_whole_file(const string& path, string& out) {
    FILE* f = std::fopen(path.c_str(), "rb");
    if (!f) return false;
    out.clear();
    char buf[8192];
    size_t n;
    while ((n = std::fread(buf, 1, sizeof(buf), f)) > 0) out.append(buf, n);
    std::fclose(f);
    return !out.empty();
}

static string parent_dir(const string& path) {
    const size_t p = path.find_last_of('/');
    if (p == string::npos || p == 0) return string("/");
    return path.substr(0, p);
}

static bool dir_exists(const string& path) {
    struct stat st {};
    return ::stat(path.c_str(), &st) == 0 && S_ISDIR(st.st_mode);
}

static bool mkdir_p(const string& dir) {
    if (dir.empty()) return false;
    if (dir_exists(dir)) return true;
    const string parent = parent_dir(dir);
    if (parent != dir && parent != "/") mkdir_p(parent);
    return ::mkdir(dir.c_str(), 0777) == 0 || errno == EEXIST;
}

static string pick_rw_path(const char* const* paths, size_t n) {
    for (size_t i = 0; i < n; ++i) {
        const string p = paths[i];
        const string d = parent_dir(p);
        if (dir_exists(d) || mkdir_p(d)) return p;
    }
    return paths[n - 1];
}

static pid_t find_game_pid() {
    DIR* d = ::opendir("/proc");
    if (!d) return -1;
    pid_t found = -1;
    while (dirent* e = ::readdir(d)) {
        if (!e->d_name[0] || e->d_name[0] < '0' || e->d_name[0] > '9') continue;
        char* end = nullptr;
        const long p = std::strtol(e->d_name, &end, 10);
        if (!end || *end || p <= 1) continue;
        string cmd;
        if (!read_whole_file("/proc/" + std::to_string(p) + "/cmdline", cmd)) continue;
        for (const char* prefix : GAME_PREFIXES) {
            if (starts_with(cmd, prefix)) {
                found = static_cast<pid_t>(p);
                break;
            }
        }
        if (found > 0) break;
    }
    ::closedir(d);
    return found;
}

// Same base semantics as the original tool (奶龙开源 game.cpp):
// the first [anon:.bss] mapping following libUE4.so's rw-p mapping.
// Falls back to libUE4.so's first mapping.
static uint64_t locate_bases(pid_t pid, uint64_t& mod_min, uint64_t& mod_max) {
    mod_min = 0;
    mod_max = 0;
    string maps;
    if (!read_whole_file("/proc/" + std::to_string(pid) + "/maps", maps)) return 0;
    uint64_t first = 0, bss = 0;
    bool armed = false;
    size_t pos = 0;
    while (pos < maps.size()) {
        size_t end = maps.find('\n', pos);
        if (end == string::npos) end = maps.size();
        const string line = maps.substr(pos, end - pos);
        pos = end + 1;
        unsigned long long s = 0, e = 0;
        char perms[8] = {0};
        if (std::sscanf(line.c_str(), "%llx-%llx %7s", &s, &e, perms) == 3) {
            const bool has_mod = line.find("libUE4.so") != string::npos;
            const bool has_bss = line.find("[anon:.bss]") != string::npos;
            if (has_mod) {
                if (!first) first = s;
                if (!mod_min || s < mod_min) mod_min = s;
                if (e > mod_max) mod_max = e;
                if (std::strstr(perms, "rw-p")) {
                    armed = true;
                    if (has_bss && !bss) bss = s;
                }
                continue;
            }
            if (armed && has_bss && !bss) bss = s;
        }
    }
    return bss ? bss : first;
}

struct Game {
    int fd = -1;
    pid_t pid = -1;
    uint64_t base = 0;
    uint64_t mod_min = 0;
    uint64_t mod_max = 0;

    void close() {
        if (fd >= 0) ::close(fd);
        fd = -1;
        pid = -1;
        base = 0;
        mod_min = mod_max = 0;
    }

    bool open(pid_t p) {
        close();
        fd = ::open(("/proc/" + std::to_string(p) + "/mem").c_str(),
                    O_RDWR | O_CLOEXEC);
        if (fd < 0) return false;
        base = locate_bases(p, mod_min, mod_max);
        if (!base) {
            close();
            return false;
        }
        pid = p;
        return true;
    }

    bool read(uint64_t addr, void* buf, size_t n) const {
        if (fd < 0) return false;
        return ::pread64(fd, buf, n, static_cast<off64_t>(addr)) ==
               static_cast<ssize_t>(n);
    }

    bool write(uint64_t addr, const void* buf, size_t n) const {
        if (fd < 0) return false;
        return ::pwrite64(fd, buf, n, static_cast<off64_t>(addr)) ==
               static_cast<ssize_t>(n);
    }

    bool r64(uint64_t addr, uint64_t& v) const { return read(addr, &v, 8); }
    bool r32(uint64_t addr, uint32_t& v) const { return read(addr, &v, 4); }
    bool f32(uint64_t addr, float& v) const { return read(addr, &v, 4); }
};

struct Cfg {
    int mode = 0;
    int fov = 110;
    int gmin = 30;
    int gmax = 100;
    int scheme = 0;  // 0=third-person only, 1=legacy global
};

static bool load_cfg(Cfg& cfg) {
    for (const char* path : CFG_PATHS) {
        string text;
        if (!read_whole_file(path, text)) continue;
        int m = 0, f = 0, a = 0, b = 0, sc = 0;
        const int n = std::sscanf(text.c_str(), "%d %d %d %d %d", &m, &f, &a, &b, &sc);
        if (n >= 2) {
            cfg.mode = m;
            cfg.fov = f;
            if (n >= 3) cfg.gmin = a;
            if (n >= 4) cfg.gmax = b;
            cfg.scheme = (n >= 5 && sc == 1) ? 1 : 0;
            return true;
        }
    }
    return false;
}

static bool file_is_empty(const string& path) {
    struct stat st {};
    return ::stat(path.c_str(), &st) != 0 || st.st_size == 0;
}

static void append_log(const string& path, const string& text) {
    struct stat st {};
    const bool over = (::stat(path.c_str(), &st) == 0 && st.st_size > 200000);
    FILE* f = std::fopen(path.c_str(), over ? "wb" : "ab");
    if (!f) return;
    if (over || file_is_empty(path)) std::fwrite("QSH-DETECT 1.39.13\n", 1, 19, f);
    std::fwrite(text.data(), 1, text.size(), f);
    std::fclose(f);
}

struct Cand {
    uint64_t pawn_off = 0;
    uint64_t obj = 0;
    uint64_t vt = 0;
    uint32_t fov_off = 0;
    float fov = 0.0f;
    float diff = 1e9f;
    bool vt_in_ue4 = false;
};

struct PFloat {
    uint64_t off = 0;
    float val = 0.0f;
    float diff = 1e9f;
};

static bool scan_object_fovs(const Game& gm, uint64_t ptr, float pov,
                             float& best_val, uint32_t& best_off,
                             float& best_diff, uint64_t& vt_out) {
    uint8_t ob[0x800];
    const ssize_t r = ::pread64(gm.fd, ob, sizeof(ob), static_cast<off64_t>(ptr));
    if (r < 0x100) return false;
    const size_t n = std::min<size_t>(static_cast<size_t>(r), sizeof(ob));
    uint64_t vt = 0;
    std::memcpy(&vt, ob, 8);
    vt_out = vt;
    best_val = 0.0f;
    best_off = 0;
    best_diff = 1e9f;
    for (size_t o = 0; o + 4 <= n; o += 4) {
        float v;
        std::memcpy(&v, ob + o, 4);
        if (!std::isfinite(v) || v < 1.0f || v > 179.0f) continue;
        const float d = std::fabs(v - pov);
        if (d < best_diff) {
            best_diff = d;
            best_off = static_cast<uint32_t>(o);
            best_val = v;
        }
    }
    return best_diff < 1e8f;
}

static void addf(string& s, const char* fmt, ...) {
    char buf[1024];
    va_list ap;
    va_start(ap, fmt);
    std::vsnprintf(buf, sizeof(buf), fmt, ap);
    va_end(ap);
    s += buf;
}

// Build one detection snapshot. Appends it to the log when changed.
static string build_snapshot(const Game& gm, pid_t pid, const Cfg& cfg) {
    string s;
    addf(s, "hb=%lld probe=v2\n", (long long)(std::time(nullptr) / 2));
    if (pid <= 0) {
        s += "未找到游戏进程，请先启动游戏并进入训练场/对局。\n";
        return s;
    }
    if (gm.fd < 0 || gm.base == 0) {
        addf(s, "pid=%d 已找到，但未找到 libUE4.so 的 .bss 映射。\n", (int)pid);
        return s;
    }

    uint64_t rf = 0, rp = 0;
    gm.r64(gm.base + KFOV_ROOT, rf);
    gm.r64(gm.base + KPLAYER_ROOT, rp);
    addf(s, "base=0x%llx rootF=0x%llx rootP=0x%llx\n",
         (unsigned long long)gm.base, (unsigned long long)rf, (unsigned long long)rp);

    // --- shared PlayerCameraManager FOV chain ---
    uint64_t a = rf, b = 0, c = 0, d = 0, e = 0;
    bool pov_ok = false;
    float pov = 0.0f;
    if (a && gm.r64(a + 0x30, b) && b &&
        gm.r64(b + 0x440, c) && c &&
        gm.r64(c + 0xE0, d) && d &&
        gm.r64(d + 0x3C8, e) && e &&
        gm.f32(e + 0x2F4, pov)) {
        pov_ok = true;
    }
    if (pov_ok) {
        addf(s, "pov=%.3f mgr=0x%llx\n", pov, (unsigned long long)e);
    } else {
        s += "pov=CHAIN_FAIL\n";
    }

    // --- local pawn chain ---
    uint64_t pa = rp, pb = 0, pc = 0, pd = 0, player = 0;
    const bool player_ok =
        pa && gm.r64(pa + 0xC0, pb) && pb &&
        gm.r64(pb + 0x88, pc) && pc &&
        gm.r64(pc + 0x30, pd) && pd &&
        gm.r64(pd + 0x36D0, player) && player;
    if (!player_ok) {
        s += "player=0 (需进入训练场/对局后再检测)\n";
        return s;
    }
    addf(s, "player=0x%llx\n", (unsigned long long)player);

    // Read the pawn in 4K pages. Also record failed pages.
    const size_t npages = static_cast<size_t>(PAWN_SCAN_SIZE / 0x1000);
    vector<uint8_t> pawn(static_cast<size_t>(PAWN_SCAN_SIZE), 0);
    vector<char> page_ok(npages, 0);
    for (size_t pg = 0; pg < npages; ++pg) {
        const uint64_t addr = player + pg * 0x1000ULL;
        const ssize_t r = ::pread64(gm.fd, pawn.data() + pg * 0x1000,
                                    0x1000, static_cast<off64_t>(addr));
        if (r == 0x1000) page_ok[pg] = 1;
    }
    auto have_range = [&](uint64_t off, size_t len) -> bool {
        if (off + len > PAWN_SCAN_SIZE) return false;
        const size_t p0 = static_cast<size_t>(off / 0x1000);
        const size_t p1 = static_cast<size_t>((off + len - 1) / 0x1000);
        for (size_t p = p0; p <= p1; ++p) if (!page_ok[p]) return false;
        return true;
    };
    auto pfloat = [&](uint64_t off, float& v) -> bool {
        if (!have_range(off, 4)) return false;
        std::memcpy(&v, pawn.data() + off, 4);
        return std::isfinite(v);
    };

    float tfpp = 0, ttpp = 0, tscope = 0;
    const bool hfpp = pfloat(0x299C, tfpp);
    const bool htpp = pfloat(0x29A0, ttpp);
    const bool hscope = pfloat(0x29A4, tscope);
    addf(s, "temp FPP=%s%.3f TPP=%s%.3f SCOPE=%s%.3f\n",
         hfpp ? "" : "?", hfpp ? tfpp : 0.0f,
         htpp ? "" : "?", htpp ? ttpp : 0.0f,
         hscope ? "" : "?", hscope ? tscope : 0.0f);

    // Dump the candidate Temp FOV block and the camera-mode bytes.
    s += "temps";
    const uint64_t toffs[] = {0x2C78ULL, 0x2C7CULL, 0x2C80ULL, 0x2C84ULL,
                              0x2C88ULL, 0x2C8CULL, 0x2C90ULL, 0x2C94ULL, 0x2C98ULL};
    for (uint64_t o : toffs) {
        float v = 0.0f;
        const bool ok = pfloat(o, v);
        addf(s, " +0x%llx=%s%.3f", (unsigned long long)o, ok ? "" : "?", ok ? v : 0.0f);
    }
    s += "\n";
    uint8_t modebytes[32] = {0};
    if (gm.read(player + 0x32C0ULL, modebytes, sizeof(modebytes))) {
        s += "moderaw +0x32c0=";
        for (int i = 0; i < 32; ++i) addf(s, "%02x", (unsigned)modebytes[i]);
        s += "\n";
        addf(s, "cam_mode +0x32cc=%u saved=%u\n",
             (unsigned)modebytes[0x0C], (unsigned)modebytes[0x0D]);
    } else {
        s += "moderaw unreadable\n";
    }

    // Always log the cached FOV of the three camera components.
    s += "camfov";
    const uint64_t cam_offs[] = {0x2CC0ULL, 0x2CD8ULL, 0x2CE8ULL};
    for (uint64_t o : cam_offs) {
        uint64_t obj = 0;
        float f = 0.0f;
        const bool ok = gm.r64(player + o, obj) && obj && gm.f32(obj + 0x64C, f);
        addf(s, " +0x%llx=%s%.3f", (unsigned long long)o, ok ? "" : "?", ok ? f : 0.0f);
    }
    s += "\n";

    // Always log the cached FOV of the other camera-like objects seen in TPP.
    s += "objfov";
    const uint64_t cand_offs[][2] = {
        {0x3628ULL, 0x2C0ULL}, {0x45B8ULL, 0x498ULL}, {0x52B0ULL, 0x198ULL},
        {0x5C28ULL, 0x46CULL}, {0x5E88ULL, 0x480ULL}, {0x2EF0ULL, 0x544ULL},
    };
    for (const auto& co : cand_offs) {
        uint64_t obj = 0;
        float f = 0.0f;
        const bool ok = gm.r64(player + co[0], obj) && obj &&
                        gm.f32(obj + co[1], f);
        addf(s, " +0x%llx=%s%.3f", (unsigned long long)co[0], ok ? "" : "?",
             ok ? f : 0.0f);
    }
    s += "\n";

    // Known 1.39.13 camera component pointers from the SDK dump.
    const uint64_t known_offs[] = {0x1DF8ULL, 0x29E0ULL, 0x29F8ULL, 0x2A08ULL};
    for (uint64_t ko : known_offs) {
        uint64_t p = 0;
        gm.r64(player + ko, p);
        if (!p) {
            addf(s, "known +0x%llx -> 0\n", (unsigned long long)ko);
            continue;
        }
        float bv = 0, bd = 1e9f;
        uint32_t bo = 0;
        uint64_t vt = 0;
        if (scan_object_fovs(gm, p, pov, bv, bo, bd, vt)) {
            addf(s, "known +0x%llx -> obj=0x%llx vt=0x%llx best_fov+0x%x=%.3f diff=%.3f\n",
                 (unsigned long long)ko, (unsigned long long)p,
                 (unsigned long long)vt, bo, bv, bd);
        } else {
            addf(s, "known +0x%llx -> obj=0x%llx (unreadable)\n",
                 (unsigned long long)ko, (unsigned long long)p);
        }
    }

    // Floats inside the pawn itself that match the current camera FOV.
    vector<PFloat> pfloats;
    for (uint64_t off = 0; off + 4 <= PAWN_SCAN_SIZE; off += 4) {
        if (!have_range(off, 4)) continue;
        float v;
        std::memcpy(&v, pawn.data() + off, 4);
        if (!std::isfinite(v) || v < 10.0f || v > 150.0f) continue;
        const float diff = pov_ok ? std::fabs(v - pov) : 999.0f;
        if (diff < 1.5f) pfloats.push_back({off, v, diff});
    }
    std::sort(pfloats.begin(), pfloats.end(),
              [](const PFloat& x, const PFloat& y) {
                  if (x.diff != y.diff) return x.diff < y.diff;
                  return x.off < y.off;
              });
    if (pfloats.size() > 16) pfloats.resize(16);
    for (const auto& f : pfloats) {
        addf(s, "pawn_float +0x%llx = %.3f diff=%.3f\n",
             (unsigned long long)f.off, f.val, f.diff);
    }

    // Scan pawn pointer fields for objects containing a FOV equal/near pov.
    vector<Cand> cands;
    uint64_t ptr_count = 0, obj_count = 0;
    for (uint64_t off = 0; off + 8 <= PAWN_SCAN_SIZE; off += 8) {
        if (!have_range(off, 8)) continue;
        uint64_t p;
        std::memcpy(&p, pawn.data() + off, 8);
        if (p < 0x10000ULL || p >= 0x800000000000ULL || (p & 7)) continue;
        if (p >= player && p < player + PAWN_SCAN_SIZE) continue;
        ++ptr_count;
        uint8_t ob[0x800];
        const ssize_t r = ::pread64(gm.fd, ob, sizeof(ob), static_cast<off64_t>(p));
        if (r < 0x100) continue;
        ++obj_count;
        const size_t n = std::min<size_t>(static_cast<size_t>(r), sizeof(ob));
        uint64_t vt = 0;
        std::memcpy(&vt, ob, 8);
        const bool vt_in = (gm.mod_min && vt >= gm.mod_min && vt < gm.mod_max);
        float best = 0, bd = 1e9f;
        uint32_t bo = 0;
        for (size_t o = 0; o + 4 <= n; o += 4) {
            float v;
            std::memcpy(&v, ob + o, 4);
            if (!std::isfinite(v) || v < 1.0f || v > 179.0f) continue;
            const float diff = pov_ok ? std::fabs(v - pov) : 999.0f;
            if (diff < bd) {
                bd = diff;
                best = v;
                bo = static_cast<uint32_t>(o);
            }
        }
        const bool hit = pov_ok && ((vt_in && bd < 2.0f) || bd < 0.25f);
        if (hit) {
            cands.push_back({off, p, vt, bo, best, bd, vt_in});
        }
    }
    std::sort(cands.begin(), cands.end(),
              [](const Cand& x, const Cand& y) {
                  if (x.diff != y.diff) return x.diff < y.diff;
                  if (x.vt_in_ue4 != y.vt_in_ue4) return x.vt_in_ue4 > y.vt_in_ue4;
                  return x.pawn_off < y.pawn_off;
              });
    if (cands.size() > 24) cands.resize(24);
    for (const auto& ca : cands) {
        addf(s, "CAM pawn+0x%llx -> obj=0x%llx vt=0x%llx vtUE4=%d fov+0x%x=%.3f diff=%.3f\n",
             (unsigned long long)ca.pawn_off, (unsigned long long)ca.obj,
             (unsigned long long)ca.vt, ca.vt_in_ue4 ? 1 : 0, ca.fov_off,
             ca.fov, ca.diff);
    }
    addf(s, "scan pages=%zu ptrs=%llu objs=%llu hits=%zu\n",
         npages, (unsigned long long)ptr_count,
         (unsigned long long)obj_count, cands.size());
    if (cands.empty() && pov_ok) {
        s += "no CAM hit (pov compared against pawn pointers)\n";
    }
    return s;
}

// Original global FOV write (shared PlayerCameraManager). Kept so the
// existing 写入 button still has a meaning in this probe build.
static bool write_global_fov(const Game& gm, const Cfg& cfg) {
    if (gm.fd < 0 || gm.base == 0) return false;
    uint64_t rf = 0;
    if (!gm.r64(gm.base + KFOV_ROOT, rf) || !rf) return false;
    uint64_t a = rf, b = 0, c = 0, d = 0, e = 0;
    if (!gm.r64(a + 0x30, b) || !b || !gm.r64(b + 0x440, c) || !c ||
        !gm.r64(c + 0xE0, d) || !d || !gm.r64(d + 0x3C8, e) || !e) return false;
    float cur = 0.0f;
    if (!gm.f32(e + 0x2F4, cur)) return false;
    const float lo = static_cast<float>(cfg.gmin);
    const float hi = static_cast<float>(cfg.gmax);
    if (cur < lo - 0.005f || cur > hi + 0.005f) return false;
    const float target = static_cast<float>(cfg.fov);
    return gm.write(e + 0x2F4, &target, sizeof(target));
}

static bool write_tpp_fov(const Game& gm, const Cfg& cfg) {
    if (gm.fd < 0 || gm.base == 0) return false;
    uint64_t rp = 0, pb = 0, pc = 0, pd = 0, player = 0;
    if (!gm.r64(gm.base + KPLAYER_ROOT, rp) || !rp) return false;
    if (!gm.r64(rp + 0xC0, pb) || !pb) return false;
    if (!gm.r64(pb + 0x88, pc) || !pc) return false;
    if (!gm.r64(pc + 0x30, pd) || !pd) return false;
    if (!gm.r64(pd + 0x36D0, player) || !player) return false;

    // Only act in third-person camera modes: PCM_Normal=0, PCM_Near=1.
    // PCM_Aim=2 / PCM_Plane=3 / PCM_FPP=4 are left untouched.
    uint8_t cam_mode = 0xff;
    if (!gm.read(player + 0x32CCULL, &cam_mode, 1)) return false;
    if (!(cam_mode == 0 || cam_mode == 1)) return false;

    uint64_t mgr = 0;
    if (!gm.r64(player + 0x11B0ULL, mgr) || !mgr) {
        // Fallback: the original global camera-manager chain.
        uint64_t rf = 0, a = 0, b = 0, c = 0, d = 0;
        if (!gm.r64(gm.base + KFOV_ROOT, rf) || !rf) return false;
        a = rf;
        if (!gm.r64(a + 0x30, b) || !b) return false;
        if (!gm.r64(b + 0x440, c) || !c) return false;
        if (!gm.r64(c + 0xE0, d) || !d) return false;
        if (!gm.r64(d + 0x3C8, mgr) || !mgr) return false;
    }
    const float target = static_cast<float>(cfg.fov);
    return gm.write(mgr + 0x2F4ULL, &target, sizeof(target));
}

static void daemonize() {
    const pid_t p = ::fork();
    if (p > 0) ::_exit(0);
    if (p < 0) return;
    ::setsid();
    const int fd = ::open("/dev/null", O_RDWR);
    if (fd >= 0) {
        ::dup2(fd, 0);
        ::dup2(fd, 1);
        ::dup2(fd, 2);
        if (fd > 2) ::close(fd);
    }
}

int main(int argc, char** argv) {
    const bool foreground = (argc > 1 && std::strcmp(argv[1], "--fg") == 0);
    if (!foreground) daemonize();

    const string info_path = pick_rw_path(INFO_PATHS, 3);
    FILE* inf = std::fopen(info_path.c_str(), "wb");
    if (inf) {
        std::fwrite("v25\n", 1, 4, inf);
        std::fclose(inf);
    }
    const string log_path = pick_rw_path(LOG_PATHS, 3);

    Game gm;
    pid_t cur_pid = -1;
    Cfg cfg;
    bool have_cfg = false;
    bool was_detect = false;
    string last_snapshot;
    uint64_t tick = 0;

    for (;;) {
        if (load_cfg(cfg)) have_cfg = true;

        const pid_t pid = find_game_pid();
        if (pid != cur_pid) {
            gm.close();
            cur_pid = pid;
            if (pid > 0) gm.open(pid);
        }
        if (pid > 0 && gm.fd < 0) gm.open(pid);

        const bool detect = have_cfg && (cfg.mode & 2);
        const bool write = have_cfg && (cfg.mode & 1);

        if (detect) {
            if (!was_detect) last_snapshot.clear();
            const string snap = build_snapshot(gm, pid, cfg);
            if (snap != last_snapshot) {
                char head[64];
                std::snprintf(head, sizeof(head), "### t=%lld\n", (long long)std::time(nullptr));
                string out = head;
                out += snap;
                append_log(log_path, out);
                last_snapshot = snap;
            }
        } else {
            last_snapshot.clear();
        }
        was_detect = detect;

        if (write) {
            if (cfg.scheme == 1) write_global_fov(gm, cfg);
            else write_tpp_fov(gm, cfg);
        }

        ++tick;
        ::usleep(500 * 1000);
    }
}
