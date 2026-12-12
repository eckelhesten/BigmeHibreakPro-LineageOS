#include "FirmwareSync.h"

#include <errno.h>
#include <fcntl.h>
#include <linux/fs.h>
#include <openssl/sha.h>
#include <stdio.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/stat.h>
#include <unistd.h>

#include <algorithm>
#include <array>
#include <vector>

namespace hibreak::firmware_sync {
namespace {

constexpr size_t kChunkBytes = 1024 * 1024;
constexpr size_t kPreloaderProbeBytes = 64 * 1024;

// The 13 slot-specific firmware partitions outside AB_OTA_PARTITIONS.
// Never includes preloader_*, misc, seccfg, nv*, protect*, proinfo, otp, waveform, or vcom.
constexpr std::array<const char*, 13> kFirmwarePartitions = {
    "lk",
    "tee",
    "gz",
    "md1img",
    "scp",
    "sspm",
    "spmfw",
    "dpm",
    "mcupm",
    "pi_img",
    "cam_vpu1",
    "cam_vpu2",
    "cam_vpu3",
};

struct UniqueFd {
    int fd = -1;
    explicit UniqueFd(int f = -1) : fd(f) {}
    ~UniqueFd() {
        if (fd >= 0) close(fd);
    }
    UniqueFd(const UniqueFd&) = delete;
    UniqueFd& operator=(const UniqueFd&) = delete;
    int get() const { return fd; }
    bool valid() const { return fd >= 0; }
};

bool IsValidSlotSuffix(const std::string& s) {
    return s == "_a" || s == "_b";
}

bool HasAnyNonZero(const uint8_t* data, size_t len) {
    for (size_t i = 0; i < len; ++i) {
        if (data[i] != 0) return true;
    }
    return false;
}

bool GetDeviceSize(int fd, uint64_t* size_out, std::string* err) {
    uint64_t size = 0;
    if (ioctl(fd, BLKGETSIZE64, &size) == 0) {
        *size_out = size;
        return true;
    }
    if (errno != ENOTTY && errno != EINVAL) {
        *err = std::string("BLKGETSIZE64 failed: ") + strerror(errno);
        return false;
    }
    struct stat st {};
    if (fstat(fd, &st) != 0) {
        *err = std::string("fstat failed: ") + strerror(errno);
        return false;
    }
    if (st.st_size < 0) {
        *err = "negative file size";
        return false;
    }
    *size_out = static_cast<uint64_t>(st.st_size);
    return true;
}

bool PreadExact(int fd, uint8_t* buf, size_t len, uint64_t offset, std::string* err) {
    size_t done = 0;
    while (done < len) {
        ssize_t r = pread(fd, buf + done, len - done, static_cast<off_t>(offset + done));
        if (r < 0) {
            if (errno == EINTR) continue;
            *err = std::string("pread failed: ") + strerror(errno);
            return false;
        }
        if (r == 0) {
            *err = "unexpected EOF during pread";
            return false;
        }
        done += static_cast<size_t>(r);
    }
    return true;
}

bool PwriteExact(int fd, const uint8_t* buf, size_t len, uint64_t offset, std::string* err) {
    size_t done = 0;
    while (done < len) {
        ssize_t w = pwrite(fd, buf + done, len - done, static_cast<off_t>(offset + done));
        if (w < 0) {
            if (errno == EINTR) continue;
            *err = std::string("pwrite failed: ") + strerror(errno);
            return false;
        }
        if (w == 0) {
            *err = "zero-byte pwrite";
            return false;
        }
        done += static_cast<size_t>(w);
    }
    return true;
}

std::string HexPrefix(const uint8_t digest[SHA256_DIGEST_LENGTH]) {
    char buf[17];
    for (int i = 0; i < 8; ++i) {
        snprintf(buf + i * 2, 3, "%02x", digest[i]);
    }
    return std::string(buf, 16);
}

bool CheckPreloaderReadable(const std::string& dst_suffix,
                            const std::string& by_name_dir,
                            const std::string& block_dir,
                            std::string* error_out) {
    const std::string pl_by_name = by_name_dir + "/preloader" + dst_suffix;
    const std::string pl_raw = block_dir + (dst_suffix == "_a" ? "/sda" : "/sdb");

    std::string chosen = pl_by_name;
    UniqueFd fd(open(pl_by_name.c_str(), O_RDONLY | O_CLOEXEC));
    if (!fd.valid() && errno == ENOENT) {
        chosen = pl_raw;
        fd.fd = open(pl_raw.c_str(), O_RDONLY | O_CLOEXEC);
    }
    if (!fd.valid()) {
        *error_out = "cannot open target preloader " + chosen + ": " + strerror(errno);
        return false;
    }

    uint64_t size = 0;
    std::string io_err;
    if (!GetDeviceSize(fd.get(), &size, &io_err)) {
        *error_out = "preloader " + chosen + ": " + io_err;
        return false;
    }
    if (size == 0) {
        *error_out = "preloader " + chosen + " has zero size";
        return false;
    }

    const size_t probe_len = static_cast<size_t>(std::min<uint64_t>(size, kPreloaderProbeBytes));
    std::vector<uint8_t> buf(probe_len);
    if (!PreadExact(fd.get(), buf.data(), probe_len, 0, &io_err)) {
        *error_out = "preloader " + chosen + ": " + io_err;
        return false;
    }
    if (!HasAnyNonZero(buf.data(), probe_len)) {
        *error_out = "target preloader " + chosen + " is blank (all zeros in first 64 KiB)";
        return false;
    }
    return true;
}

bool SyncOnePartition(const char* name,
                      const std::string& src_suffix,
                      const std::string& dst_suffix,
                      const std::string& by_name_dir,
                      std::vector<uint8_t>& src_buf,
                      std::vector<uint8_t>& dst_buf,
                      const std::vector<uint8_t>& zero_buf,
                      uint64_t* bytes_written_out,
                      std::string* log_line,
                      std::string* error_out) {
    const std::string src_path = by_name_dir + "/" + name + src_suffix;
    const std::string dst_path = by_name_dir + "/" + name + dst_suffix;

    UniqueFd src_fd(open(src_path.c_str(), O_RDONLY | O_CLOEXEC));
    if (!src_fd.valid()) {
        *error_out = "open " + src_path + " failed: " + strerror(errno);
        return false;
    }
    UniqueFd dst_fd(open(dst_path.c_str(), O_RDWR | O_CLOEXEC));
    if (!dst_fd.valid()) {
        *error_out = "open " + dst_path + " failed: " + strerror(errno);
        return false;
    }

    uint64_t src_size = 0;
    uint64_t dst_size = 0;
    std::string io_err;
    if (!GetDeviceSize(src_fd.get(), &src_size, &io_err)) {
        *error_out = src_path + ": " + io_err;
        return false;
    }
    if (!GetDeviceSize(dst_fd.get(), &dst_size, &io_err)) {
        *error_out = dst_path + ": " + io_err;
        return false;
    }
    if (src_size == 0 || dst_size == 0) {
        *error_out = std::string(name) + ": zero partition size";
        return false;
    }

    const uint64_t copy_len = std::min(src_size, dst_size);

    // If source is larger than destination (e.g. tee_b 11 MiB -> tee_a 5 MiB), verify the
    // trailing region is all zeros before writing anything so we never partially overwrite dst
    // on failure or silently truncate firmware data.
    for (uint64_t off = copy_len; off < src_size;) {
        const size_t n = static_cast<size_t>(std::min<uint64_t>(kChunkBytes, src_size - off));
        if (!PreadExact(src_fd.get(), src_buf.data(), n, off, &io_err)) {
            *error_out = src_path + " tail: " + io_err;
            return false;
        }
        if (HasAnyNonZero(src_buf.data(), n)) {
            *error_out = std::string(name) + src_suffix + " has non-zero data past dst size";
            return false;
        }
        off += n;
    }

    SHA256_CTX src_ctx;
    SHA256_Init(&src_ctx);

    bool src_any_nonzero = false;
    uint64_t written = 0;

    for (uint64_t off = 0; off < copy_len;) {
        const size_t n = static_cast<size_t>(std::min<uint64_t>(kChunkBytes, copy_len - off));
        if (!PreadExact(src_fd.get(), src_buf.data(), n, off, &io_err)) {
            *error_out = src_path + ": " + io_err;
            return false;
        }
        SHA256_Update(&src_ctx, src_buf.data(), n);
        if (!src_any_nonzero && HasAnyNonZero(src_buf.data(), n)) {
            src_any_nonzero = true;
        }
        if (!PreadExact(dst_fd.get(), dst_buf.data(), n, off, &io_err)) {
            *error_out = dst_path + ": " + io_err;
            return false;
        }
        if (memcmp(src_buf.data(), dst_buf.data(), n) != 0) {
            if (!PwriteExact(dst_fd.get(), src_buf.data(), n, off, &io_err)) {
                *error_out = dst_path + ": " + io_err;
                return false;
            }
            written += n;
        }
        off += n;
    }

    if (!src_any_nonzero) {
        *error_out = "source " + std::string(name) + src_suffix + " is all zeros";
        return false;
    }

    // If destination is larger than source (e.g. tee_a 5 MiB -> tee_b 11 MiB), zero any
    // non-zero tail bytes in destination.
    for (uint64_t off = copy_len; off < dst_size;) {
        const size_t n = static_cast<size_t>(std::min<uint64_t>(kChunkBytes, dst_size - off));
        if (!PreadExact(dst_fd.get(), dst_buf.data(), n, off, &io_err)) {
            *error_out = dst_path + " tail: " + io_err;
            return false;
        }
        if (HasAnyNonZero(dst_buf.data(), n)) {
            if (!PwriteExact(dst_fd.get(), zero_buf.data(), n, off, &io_err)) {
                *error_out = dst_path + " tail zero: " + io_err;
                return false;
            }
            written += n;
        }
        off += n;
    }

    uint8_t src_digest[SHA256_DIGEST_LENGTH];
    SHA256_Final(src_digest, &src_ctx);

    if (written > 0) {
        if (fsync(dst_fd.get()) != 0) {
            *error_out = dst_path + " fsync failed: " + strerror(errno);
            return false;
        }
        (void)posix_fadvise(dst_fd.get(), 0, 0, POSIX_FADV_DONTNEED);

        SHA256_CTX dst_ctx;
        SHA256_Init(&dst_ctx);
        for (uint64_t off = 0; off < copy_len;) {
            const size_t n = static_cast<size_t>(std::min<uint64_t>(kChunkBytes, copy_len - off));
            if (!PreadExact(dst_fd.get(), dst_buf.data(), n, off, &io_err)) {
                *error_out = dst_path + " verify: " + io_err;
                return false;
            }
            SHA256_Update(&dst_ctx, dst_buf.data(), n);
            off += n;
        }
        uint8_t dst_digest[SHA256_DIGEST_LENGTH];
        SHA256_Final(dst_digest, &dst_ctx);

        if (memcmp(src_digest, dst_digest, SHA256_DIGEST_LENGTH) != 0) {
            *error_out = std::string(name) + dst_suffix + " SHA-256 verification failed";
            return false;
        }
    }

    *bytes_written_out = written;
    char line[160];
    snprintf(line, sizeof(line), "%s%s->%s: %llu->%llu B, wrote %llu B, sha256=%s",
             name, src_suffix.c_str(), dst_suffix.c_str(),
             static_cast<unsigned long long>(src_size),
             static_cast<unsigned long long>(dst_size),
             static_cast<unsigned long long>(written),
             HexPrefix(src_digest).c_str());
    *log_line = line;
    return true;
}

}  // namespace

bool SyncInactiveSlotFirmware(const std::string& src_suffix,
                              const std::string& dst_suffix,
                              SyncStats* stats,
                              std::string* error_out,
                              const LogFn& log_fn,
                              const std::string& by_name_dir,
                              const std::string& block_dir) {
    if (!IsValidSlotSuffix(src_suffix) || !IsValidSlotSuffix(dst_suffix) ||
        src_suffix == dst_suffix) {
        if (error_out) {
            *error_out = "invalid slot pair: " + src_suffix + " -> " + dst_suffix;
        }
        return false;
    }

    std::string err;
    if (!CheckPreloaderReadable(dst_suffix, by_name_dir, block_dir, &err)) {
        if (error_out) *error_out = err;
        return false;
    }

    std::vector<uint8_t> src_buf(kChunkBytes);
    std::vector<uint8_t> dst_buf(kChunkBytes);
    const std::vector<uint8_t> zero_buf(kChunkBytes, 0);

    SyncStats local_stats;
    for (const char* part : kFirmwarePartitions) {
        uint64_t written = 0;
        std::string log_line;
        if (!SyncOnePartition(part, src_suffix, dst_suffix, by_name_dir,
                              src_buf, dst_buf, zero_buf,
                              &written, &log_line, &err)) {
            if (error_out) *error_out = err;
            return false;
        }
        if (log_fn) log_fn(log_line);
        local_stats.partitions_synced++;
        local_stats.bytes_written += written;
    }

    if (stats) *stats = local_stats;
    return true;
}

}  // namespace hibreak::firmware_sync
