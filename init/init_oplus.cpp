/*
 * Copyright (C) 2022-2023 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#include <android-base/logging.h>
#include <android-base/properties.h>

#define _REALLY_INCLUDE_SYS__SYSTEM_PROPERTIES_H_
#include <sys/_system_properties.h>

using android::base::GetProperty;

/*
 * SetProperty does not allow updating read only properties and as a result
 * does not work for our use case. Write "OverrideProperty" to do practically
 * the same thing as "SetProperty" without this restriction.
 */
void OverrideProperty(const char* name, const char* value) {
    size_t valuelen = strlen(value);

    prop_info* pi = (prop_info*)__system_property_find(name);
    if (pi != nullptr) {
        __system_property_update(pi, value, valuelen);
    } else {
        __system_property_add(name, strlen(name), value, valuelen);
    }
}

void SetModelProperties(const char* model) {
    OverrideProperty("ro.product.product.model", model);
    OverrideProperty("ro.product.system.model", model);
    OverrideProperty("ro.product.system_ext.model", model);
    OverrideProperty("ro.product.vendor.model", model);
    OverrideProperty("ro.product.vendor_dlkm.model", model);
    OverrideProperty("ro.product.system_dlkm.model", model);
    OverrideProperty("ro.product.odm.model", model);
}

/*
 * Only for read-only properties. Properties that can be wrote to more
 * than once should be set in a typical init script (e.g. init.oplus.hw.rc)
 * after the original property has been set.
 */
void vendor_load_properties() {
    auto device = GetProperty("ro.product.product.device", "");
    auto prjname = std::stoi(GetProperty("ro.boot.prjname", "0"));
    auto rf_version = std::stoi(GetProperty("ro.boot.rf_version", "0"));

    switch (prjname) {
        // lunaa
        case 21603: // CN
            SetModelProperties("RMX3361");
            break;
        case 21675: // IN
            SetModelProperties("RMX3360");
            break;
        case 21676: // EU
            SetModelProperties("RMX3363");
            break;
        // martini
        case 20820: // CN
            SetModelProperties("MT2110");
            break;
        case 20821: // IN
            SetModelProperties("MT2111");
            break;
        default:
            LOG(ERROR) << "Unexpected project name: " << prjname;
    }

    switch (rf_version) {
        case 11: // CN
            if (device == "OnePlus9") {
                SetModelProperties("LE2110");
            } else if (device == "OnePlus9Pro") {
                SetModelProperties("LE2120");
            }
            break;
        case 12: // TMO
            if (device == "OnePlus9") {
                SetModelProperties("LE2117");
            } else if (device == "OnePlus9Pro") {
                SetModelProperties("LE2127");
            }
            break;
        case 13: // IN
            if (device == "OnePlus9") {
                SetModelProperties("LE2111");
            } else if (device == "OnePlus9Pro") {
                SetModelProperties("LE2121");
            }
            break;
        case 21: // EU
            if (device == "OnePlus9") {
                SetModelProperties("LE2113");
            } else if (device == "OnePlus9Pro") {
                SetModelProperties("LE2123");
            }
            break;
        case 22: // NA
            if (device == "OnePlus9") {
                SetModelProperties("LE2115");
            } else if (device == "OnePlus9Pro") {
                SetModelProperties("LE2125");
            }
            break;
        default:
            LOG(ERROR) << "Unexpected RF version: " << rf_version;
    }
}
