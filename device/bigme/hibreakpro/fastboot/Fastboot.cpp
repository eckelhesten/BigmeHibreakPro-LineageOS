#include "Fastboot.h"

#include <algorithm>

#include <android-base/logging.h>
#include <android-base/properties.h>
#include <android-base/stringprintf.h>
#include <android-base/strings.h>

#include "FirmwareSync.h"

namespace android {
namespace hardware {
namespace fastboot {
namespace V1_1 {
namespace implementation {

namespace {

Result RunSyncFirmware() {
    const std::string src_suffix = android::base::GetProperty("ro.boot.slot_suffix", "");
    std::string dst_suffix;
    if (src_suffix == "_a") {
        dst_suffix = "_b";
    } else if (src_suffix == "_b") {
        dst_suffix = "_a";
    } else {
        LOG(ERROR) << "sync-firmware: unexpected ro.boot.slot_suffix='" << src_suffix << "'";
        return {Status::FAILURE_UNKNOWN, "unknown active slot"};
    }

    hibreak::firmware_sync::SyncStats stats;
    std::string err;
    const bool ok = hibreak::firmware_sync::SyncInactiveSlotFirmware(
            src_suffix, dst_suffix, &stats, &err,
            [](const std::string& line) { LOG(INFO) << "sync-firmware: " << line; });
    if (!ok) {
        LOG(ERROR) << "sync-firmware failed: " << err;
        return {Status::FAILURE_UNKNOWN, err};
    }

    const double mib = static_cast<double>(stats.bytes_written) / (1024.0 * 1024.0);
    const std::string msg = android::base::StringPrintf(
            "synced %zu parts (%.1f MiB, %s->%s)",
            stats.partitions_synced, mib, src_suffix.c_str(), dst_suffix.c_str());
    LOG(INFO) << "sync-firmware: " << msg;
    return {Status::SUCCESS, msg};
}

}  // namespace

Return<void> Fastboot::getPartitionType(const hidl_string& /* partitionName */,
                                        getPartitionType_cb _hidl_cb) {
    _hidl_cb(FileSystemType::RAW, {Status::SUCCESS, ""});
    return Void();
}

Return<void> Fastboot::doOemCommand(const hidl_string& oemCmd, doOemCommand_cb _hidl_cb) {
    auto args = android::base::Split(android::base::Trim(oemCmd), " ");
    args.erase(std::remove_if(args.begin(), args.end(),
                              [](const std::string& s) { return s.empty(); }),
               args.end());
    if (args.size() < 2 || args[0] != "oem") {
        _hidl_cb({Status::INVALID_ARGUMENT, "Invalid OEM command"});
        return Void();
    }
    if (args.size() == 2 && args[1] == "sync-firmware") {
        _hidl_cb(RunSyncFirmware());
        return Void();
    }
    _hidl_cb({Status::FAILURE_UNKNOWN, "Unknown OEM command"});
    return Void();
}

Return<void> Fastboot::getVariant(getVariant_cb _hidl_cb) {
    _hidl_cb("NA", {Status::SUCCESS, ""});
    return Void();
}

Return<void> Fastboot::getOffModeChargeState(getOffModeChargeState_cb _hidl_cb) {
    _hidl_cb(false, {Status::SUCCESS, ""});
    return Void();
}

Return<void> Fastboot::getBatteryVoltageFlashingThreshold(
        getBatteryVoltageFlashingThreshold_cb _hidl_cb) {
    _hidl_cb(0, {Status::SUCCESS, ""});
    return Void();
}

Return<void> Fastboot::doOemSpecificErase(doOemSpecificErase_cb _hidl_cb) {
    _hidl_cb({Status::NOT_SUPPORTED, "Command not supported"});
    return Void();
}

extern "C" IFastboot* HIDL_FETCH_IFastboot(const char* /* name */) {
    return new Fastboot();
}

}  // namespace implementation
}  // namespace V1_1
}  // namespace fastboot
}  // namespace hardware
}  // namespace android
