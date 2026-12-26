#ifndef _POSIX_C_SOURCE
#define _POSIX_C_SOURCE 200809L
#endif

#include "libretro_rtc.h"

#include <errno.h>
#include <fcntl.h>
#include <stdatomic.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

#define RTC_PATH_MAX 4096
#define RTC_BACKUP_SLOTS_MAX 100u
#define RTC_COPY_CHUNK 8192

static atomic_uint g_tmp_seq = 0;

LibretroSaveClassification libretro_rtc_classify_save_size(size_t file_size, size_t sram_size, size_t rtc_size) {
    if (sram_size == 0 || file_size < sram_size) return LIBRETRO_SAVE_CLASS_UNKNOWN;
    size_t footer = file_size - sram_size;
    if (footer == 0) return LIBRETRO_SAVE_CLASS_PURE_SRAM;
    if (rtc_size == 0) return LIBRETRO_SAVE_CLASS_UNKNOWN; /* never silently drop an RTC footer */
    if (footer == LIBRETRO_RTC_FOOTER_VBA_BYTES && rtc_size >= LIBRETRO_RTC_FOOTER_VBA_BYTES) {
        return LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_44;
    }
    if (footer == LIBRETRO_RTC_FOOTER_MGBA_BYTES && rtc_size >= LIBRETRO_RTC_FOOTER_MGBA_BYTES) {
        return LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_48;
    }
    if (footer == rtc_size) return LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_EXACT;
    return LIBRETRO_SAVE_CLASS_UNKNOWN;
}

size_t libretro_rtc_footer_bytes(LibretroSaveClassification cls, size_t rtc_size) {
    switch (cls) {
        case LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_44: return LIBRETRO_RTC_FOOTER_VBA_BYTES;
        case LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_48: return LIBRETRO_RTC_FOOTER_MGBA_BYTES;
        case LIBRETRO_SAVE_CLASS_SRAM_PLUS_RTC_EXACT: return rtc_size;
        default: return 0;
    }
}

static bool ranges_overlap(const void* a, size_t a_len, const void* b, size_t b_len) {
    uintptr_t a0 = (uintptr_t)a, b0 = (uintptr_t)b;
    return a0 < b0 + b_len && b0 < a0 + a_len;
}

static bool format_path(char* out, size_t cap, const char* fmt_base, const char* suffix, unsigned n, bool numbered) {
    int w = numbered ? snprintf(out, cap, "%s%s%u", fmt_base, suffix, n) : snprintf(out, cap, "%s%s", fmt_base, suffix);
    return w > 0 && (size_t)w < cap;
}

static bool make_tmp_path(char* out, size_t cap, const char* target) {
    unsigned seq = atomic_fetch_add(&g_tmp_seq, 1u);
    int w = snprintf(out, cap, "%s.tmp.%ld.%u", target, (long)getpid(), seq);
    return w > 0 && (size_t)w < cap;
}

static bool write_all(int fd, const uint8_t* p, size_t n) {
    while (n > 0) {
        ssize_t w = write(fd, p, n);
        if (w < 0) {
            if (errno == EINTR) continue;
            return false;
        }
        if (w == 0) return false;
        p += (size_t)w;
        n -= (size_t)w;
    }
    return true;
}

/* Reads up to n bytes; returns the count read (short only at EOF) or -1 on error. */
static ssize_t read_full(int fd, uint8_t* p, size_t n) {
    size_t total = 0;
    while (total < n) {
        ssize_t r = read(fd, p + total, n - total);
        if (r < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (r == 0) break;
        total += (size_t)r;
    }
    return (ssize_t)total;
}

static void fsync_parent_dir(const char* path) {
    char dir[RTC_PATH_MAX];
    size_t len = strlen(path);
    if (len >= sizeof(dir)) return;
    memcpy(dir, path, len + 1);
    char* slash = strrchr(dir, '/');
    if (!slash) {
        dir[0] = '.';
        dir[1] = '\0';
    } else if (slash == dir) {
        dir[1] = '\0';
    } else {
        *slash = '\0';
    }
    int fd = open(dir, O_RDONLY);
    if (fd >= 0) {
        (void)fsync(fd);
        (void)close(fd);
    }
}

/* Open a regular file read-only and report its exact size. */
static int open_regular(const char* path, size_t* out_size) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    struct stat st;
    if (fstat(fd, &st) != 0 || !S_ISREG(st.st_mode) || st.st_size < 0 ||
        (uintmax_t)st.st_size > (uintmax_t)SIZE_MAX) {
        close(fd);
        errno = EINVAL;
        return -1;
    }
    *out_size = (size_t)st.st_size;
    return fd;
}

/* Byte-compare two open files from their start. */
static bool files_identical(int fd_a, int fd_b) {
    uint8_t a[RTC_COPY_CHUNK], b[RTC_COPY_CHUNK];
    if (lseek(fd_a, 0, SEEK_SET) != 0 || lseek(fd_b, 0, SEEK_SET) != 0) return false;
    for (;;) {
        ssize_t ra = read_full(fd_a, a, sizeof(a));
        ssize_t rb = read_full(fd_b, b, sizeof(b));
        if (ra < 0 || rb < 0 || ra != rb) return false;
        if (ra == 0) return true;
        if (memcmp(a, b, (size_t)ra) != 0) return false;
    }
}

/* Copy src_fd (from its start) into a new fsynced temp file. */
static bool copy_to_tmp(int src_fd, const char* tmp_path) {
    if (lseek(src_fd, 0, SEEK_SET) != 0) return false;
    int out = open(tmp_path, O_WRONLY | O_CREAT | O_EXCL, 0600);
    if (out < 0) return false;
    uint8_t buf[RTC_COPY_CHUNK];
    bool ok = true;
    for (;;) {
        ssize_t r = read_full(src_fd, buf, sizeof(buf));
        if (r < 0) { ok = false; break; }
        if (r == 0) break;
        if (!write_all(out, buf, (size_t)r)) { ok = false; break; }
    }
    if (ok && fsync(out) != 0) ok = false;
    if (close(out) != 0) ok = false;
    if (!ok) unlink(tmp_path);
    return ok;
}

/* Publish tmp_path at dst_path without ever replacing an existing dst_path. */
static bool publish_no_clobber(const char* tmp_path, const char* dst_path, bool* out_exists) {
    *out_exists = false;
    if (link(tmp_path, dst_path) == 0) {
        unlink(tmp_path);
        return true;
    }
    if (errno == EEXIST) {
        *out_exists = true;
        return false;
    }
    /* Filesystems without hard links: rename only if the target is still absent. */
    struct stat st;
    if (stat(dst_path, &st) == 0) {
        *out_exists = true;
        return false;
    }
    if (errno != ENOENT) return false;
    return rename(tmp_path, dst_path) == 0;
}

bool libretro_rtc_preserve_backup(const char* save_path, char* out_backup_path, size_t out_backup_cap) {
    if (!save_path || save_path[0] == '\0') return false;
    size_t src_size = 0;
    int src = open_regular(save_path, &src_size);
    if (src < 0) return false;
    (void)src_size;

    char tmp_path[RTC_PATH_MAX];
    char bak_path[RTC_PATH_MAX];
    bool ok = false;
    bool tmp_ready = false;

    for (unsigned slot = 0; slot < RTC_BACKUP_SLOTS_MAX; slot++) {
        if (!format_path(bak_path, sizeof(bak_path), save_path, slot == 0 ? ".bak" : ".bak.", slot, slot != 0)) break;

        /* An identical earlier backup already preserves these bytes. */
        size_t existing_size = 0;
        int existing = open_regular(bak_path, &existing_size);
        if (existing >= 0) {
            bool same = existing_size == src_size && files_identical(src, existing);
            close(existing);
            if (same) { ok = true; break; }
            continue;
        }
        if (errno != ENOENT) continue; /* something else occupies this slot: never touch it */

        if (!tmp_ready) {
            if (!make_tmp_path(tmp_path, sizeof(tmp_path), save_path) || !copy_to_tmp(src, tmp_path)) break;
            tmp_ready = true;
        }
        bool exists = false;
        if (publish_no_clobber(tmp_path, bak_path, &exists)) {
            tmp_ready = false;
            fsync_parent_dir(bak_path);
            ok = true;
            break;
        }
        if (!exists) break;
    }

    if (tmp_ready) unlink(tmp_path);
    close(src);
    if (ok && out_backup_path && out_backup_cap > 0) {
        size_t len = strlen(bak_path);
        if (len < out_backup_cap) {
            memcpy(out_backup_path, bak_path, len + 1);
        } else {
            out_backup_path[0] = '\0';
        }
    }
    return ok;
}

bool libretro_rtc_load_save_file(const char* save_path, void* sram_ptr, size_t sram_size,
                                 void* rtc_ptr, size_t rtc_size, LibretroSaveClassification* out_class) {
    if (out_class) *out_class = LIBRETRO_SAVE_CLASS_UNKNOWN;
    if (!save_path || !sram_ptr || sram_size == 0) return false;
    if (!rtc_ptr) rtc_size = 0;
    if (rtc_size > 0 && ranges_overlap(sram_ptr, sram_size, rtc_ptr, rtc_size)) return false;

    size_t file_size = 0;
    int fd = open_regular(save_path, &file_size);
    if (fd < 0) return false;

    LibretroSaveClassification cls = libretro_rtc_classify_save_size(file_size, sram_size, rtc_size);
    if (out_class) *out_class = cls;
    if (cls == LIBRETRO_SAVE_CLASS_UNKNOWN) {
        close(fd);
        fprintf(stderr, "Unrecognized save size: file has %zu bytes, core expects %zu SRAM + %zu RTC bytes\n",
                file_size, sram_size, rtc_size);
        (void)libretro_rtc_preserve_backup(save_path, NULL, 0);
        return false;
    }

    /* Stage the whole file so a short read can never half-clobber live SRAM/RTC. */
    uint8_t* staging = (uint8_t*)malloc(file_size);
    if (!staging) {
        close(fd);
        return false;
    }
    ssize_t rd = read_full(fd, staging, file_size);
    uint8_t extra;
    ssize_t tail = (rd == (ssize_t)file_size) ? read_full(fd, &extra, 1) : -1;
    close(fd);
    if (rd != (ssize_t)file_size || tail != 0) {
        free(staging);
        return false;
    }

    size_t footer = libretro_rtc_footer_bytes(cls, rtc_size);
    memcpy(sram_ptr, staging, sram_size);
    if (rtc_size > 0) {
        memset(rtc_ptr, 0, rtc_size);
        if (footer > 0) memcpy(rtc_ptr, staging + sram_size, footer);
    }
    free(staging);
    return true;
}

bool libretro_rtc_flush_save_file(const char* save_path, const void* sram_ptr, size_t sram_size,
                                  const void* rtc_ptr, size_t rtc_size) {
    if (!save_path || save_path[0] == '\0' || !sram_ptr || sram_size == 0) return false;
    if (!rtc_ptr) rtc_size = 0;

    /* 1. Never clobber an existing file we do not recognize without keeping a copy. */
    struct stat st;
    if (stat(save_path, &st) == 0) {
        if (!S_ISREG(st.st_mode)) return false;
        size_t existing = (size_t)st.st_size;
        if (libretro_rtc_classify_save_size(existing, sram_size, rtc_size) == LIBRETRO_SAVE_CLASS_UNKNOWN &&
            !libretro_rtc_preserve_backup(save_path, NULL, 0)) {
            return false;
        }
    } else if (errno != ENOENT) {
        return false;
    }

    /* 2-3. Sibling temp file, every step checked. */
    char tmp_path[RTC_PATH_MAX];
    if (!make_tmp_path(tmp_path, sizeof(tmp_path), save_path)) return false;
    int fd = open(tmp_path, O_WRONLY | O_CREAT | O_EXCL, 0600);
    if (fd < 0) return false;
    bool ok = write_all(fd, (const uint8_t*)sram_ptr, sram_size);
    if (ok && rtc_size > 0) ok = write_all(fd, (const uint8_t*)rtc_ptr, rtc_size);
    if (ok && fsync(fd) != 0) ok = false;
    if (close(fd) != 0) ok = false;
    if (!ok) {
        unlink(tmp_path);
        return false;
    }

    /* 4. Atomic replace. */
    if (rename(tmp_path, save_path) != 0) {
        unlink(tmp_path);
        return false;
    }
    fsync_parent_dir(save_path);
    return true;
}
