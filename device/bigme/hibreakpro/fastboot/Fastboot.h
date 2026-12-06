#pragma once

#include <android/hardware/fastboot/1.1/IFastboot.h>
#include <hidl/Status.h>

namespace android {
namespace hardware {
namespace fastboot {
namespace V1_1 {
namespace implementation {

using ::android::hardware::hidl_string;
using ::android::hardware::Return;
using ::android::hardware::Void;
using ::android::hardware::fastboot::V1_0::FileSystemType;
using ::android::hardware::fastboot::V1_0::Result;
using ::android::hardware::fastboot::V1_0::Status;

struct Fastboot : public IFastboot {
    Return<void> getPartitionType(const hidl_string& partitionName,
                                  getPartitionType_cb _hidl_cb) override;
    Return<void> doOemCommand(const hidl_string& oemCmd, doOemCommand_cb _hidl_cb) override;
    Return<void> getVariant(getVariant_cb _hidl_cb) override;
    Return<void> getOffModeChargeState(getOffModeChargeState_cb _hidl_cb) override;
    Return<void> getBatteryVoltageFlashingThreshold(
            getBatteryVoltageFlashingThreshold_cb _hidl_cb) override;
    Return<void> doOemSpecificErase(doOemSpecificErase_cb _hidl_cb) override;
};

extern "C" IFastboot* HIDL_FETCH_IFastboot(const char* name);

}  // namespace implementation
}  // namespace V1_1
}  // namespace fastboot
}  // namespace hardware
}  // namespace android
