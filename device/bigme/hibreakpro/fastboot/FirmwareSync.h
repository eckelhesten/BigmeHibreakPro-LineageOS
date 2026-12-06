#pragma once

#include <cstdint>
#include <functional>
#include <string>

namespace hibreak::firmware_sync {

struct SyncStats {
    size_t partitions_synced = 0;
    uint64_t bytes_written = 0;
};

using LogFn = std::function<void(const std::string&)>;

// Mirrors all 13 slot-specific low-level firmware partitions from src_suffix ("_a" or "_b")
// to the opposite slot dst_suffix ("_b" or "_a"), performs a read-only sanity check on the
// target preloader boot LU, compares before writing to minimize flash wear, fsyncs, and
// verifies every synced partition by read-back SHA-256.
bool SyncInactiveSlotFirmware(const std::string& src_suffix,
                              const std::string& dst_suffix,
                              SyncStats* stats,
                              std::string* error_out,
                              const LogFn& log_fn = {},
                              const std::string& by_name_dir = "/dev/block/by-name",
                              const std::string& block_dir = "/dev/block");

}  // namespace hibreak::firmware_sync
