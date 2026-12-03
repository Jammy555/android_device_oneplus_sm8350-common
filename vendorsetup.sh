#!/bin/bash

# Determine paths
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
TOP_DIR="$(cd "${SCRIPT_DIR}/../../.." && pwd)"
PATCH_DIR="${SCRIPT_DIR}/patches"

CLEANED_REPOS=""

apply_patch() {
    local rel_target="$1"
    local patch_file="$2"
    local name="$3"

    local target_dir="${TOP_DIR}/${rel_target}"
    local patch_path="${PATCH_DIR}/${patch_file}"

    if [ ! -d "${target_dir}" ]; then
        echo "[-] ${rel_target}: directory not found, skipping (${name})"
        return 0
    fi

    if [ ! -f "${patch_path}" ]; then
        echo "[-] ${patch_file}: patch file not found, skipping (${name})"
        return 0
    fi

    pushd "${target_dir}" >/dev/null || return 1

    # Check if this repository has already been checked/cleaned in this run
    case "${CLEANED_REPOS}" in
        *" ${rel_target} "*)
            # Already checked and cleaned once during this run; do not wipe subsequent patches
            ;;
        *)
            CLEANED_REPOS="${CLEANED_REPOS} ${rel_target} "
            if [ -n "$(git status --porcelain 2>/dev/null)" ]; then
                echo "[*] ${rel_target}: Dirty changes detected. Restoring clean state..."
                git restore ./ 2>/dev/null || git checkout ./ 2>/dev/null
                git restore --staged ./ 2>/dev/null
                git clean -fd >/dev/null 2>&1
            fi
            ;;
    esac

    # Check and apply patch as dirty working-tree changes (NOT as a git commit)
    if git apply --reverse --check "${patch_path}" >/dev/null 2>&1; then
        echo "[+] ${rel_target}: Already applied / merged (${name})"
    elif git apply --check "${patch_path}" >/dev/null 2>&1; then
        git apply "${patch_path}"
        echo "[+] ${rel_target}: Successfully applied (${name})"
    else
        echo "========================================================================"
        echo " [!] ERROR: Failed to apply patch for ${rel_target}"
        echo " Patch Name: ${name}"
        echo " Patch File: ${patch_file}"
        echo " Details of failure:"
        git apply --check "${patch_path}"
        echo "========================================================================"
    fi

    popd >/dev/null
}

# Apply PowerTools HAL integration patches
apply_patch "hardware/google/pixel" "hardware_google_pixel_libperfmgr_release_disabled_requests.patch" "libperfmgr: release disabled boost requests" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/lineage/interfaces" "hardware_lineage_interfaces_power_profile_hints.patch" "Power HAL: apply the selected device profile" || { return 1 2>/dev/null || exit 1; }

# Apply patches to frameworks/base
apply_patch "frameworks/base" "0001-CachedAppOptimizer-Fix-out-of-bounds-exception-for-F.patch" "CachedAppOptimizer FULL Compaction Fix"
apply_patch "frameworks/base" "frameworks_base_camera2_high_speed_ranges_from_supported_target.patch" "camera2: take high speed fps ranges from a supported target"
apply_patch "frameworks/base" "frameworks_base_appwidget_no_state_load_while_locked.patch" "AppWidgetService: do not load or save widget state for a credential-locked user"
apply_patch "frameworks/base" "frameworks_base_camera2_remember_missing_vendor_tags.patch" "camera2: remember a metadata key whose tag does not exist to eliminate lookup flooding"
apply_patch "frameworks/base" "frameworks_base_alarm_manager_wake_only_epollwakeup.patch" "AlarmManager: only genuine wake alarms need kernel wakeup sources"
apply_patch "frameworks/base" "frameworks_base_textinterpolator_lockscreen_clock_glyph_exception.patch" "TextInterpolator: Catch and ignore inconsistent glyph layout exceptions in lockscreen clock"
apply_patch "frameworks/base" "frameworks_base_systemui_magnetic_notif_haptics_scale.patch" "SystemUI: widen magnetic notification pull haptic scale for 3-level LRA contrast" || { return 1 2>/dev/null || exit 1; }
apply_patch "frameworks/base" "frameworks_base_vibrator_empty_frequency_profile.patch" "VibratorInfo: skip error log for canonical empty FrequencyProfile"
apply_patch "frameworks/base" "frameworks_base_vibrator_unknown_usage_fallback.patch" "VibrationSettings: fallback USAGE_UNKNOWN to haptic intensity when media vibration is off"
apply_patch "frameworks/base" "frameworks_base_systemui_slider_haptics_single_tick.patch" "SystemUI: match volume slider single-tick and 5% brightness haptics to QS bar"
apply_patch "frameworks/libs/systemui" "frameworks_libs_systemui_msdl_drag_continuous_single_tick.patch" "MSDL: use single LOW_TICK instead of 5-tick burst for DRAG_INDICATOR_CONTINUOUS"
apply_patch "frameworks/base" "frameworks_base_audio_bt_a2dp_sharing_software_route.patch" "AudioService: route a shared A2DP sink to the software Bluetooth module"
apply_patch "frameworks/base" "frameworks_base_settings_gameprops_early_bind_safety.patch" "Settings & GameProps: guard early process bind against premature SettingsProvider init and watch feature NPE"
apply_patch "frameworks/base" "frameworks_base_systemui_udfps_rotate_sensor_rect.patch" "SystemUI: copy and rotate UDFPS sensorRect in UdfpsControllerOverlay"
apply_patch "frameworks/base" "frameworks_base_systemui_udfps_hw_canvas.patch" "SystemUI: draw UDFPS illumination dot via hardware canvas for UBWC inline rotation"
apply_patch "frameworks/base" "frameworks_base_hdr_brightness_and_ui_stability.patch" "DisplayDeviceConfig, QuickLaunch & GraphicsEnvironment: enable secondary HDR brightness curve, defer input monitor disposal, and guard null ANGLE resources"

# Apply patches to frameworks/native
apply_patch "frameworks/native" "frameworks_native_ahardwarebuffer_qti_p010_venus.patch" "libnativewindow: treat QTI YCbCr_420_P010_VENUS as YUV in lockPlanes"
apply_patch "frameworks/native" "frameworks_native_udfps_opaque_bg_composition.patch" "surfaceflinger: force background client composition beneath UDFPS touched layer even when underlying layer is opaque" || { return 1 2>/dev/null || exit 1; }

# Apply patches to frameworks/av
apply_patch "frameworks/av" "frameworks_av_apm_spatialized_reroute_same_criteria.patch" "audio policy: checkSpatializedClientsReroute() uses the same spatialization criteria as getOutputForDevices() (spatializer output open, not direct/offload, no preferred mixer), so a 5.1 track on a direct A2DP output with spatial audio off is not invalidated on every route update (AOSP 5b48de04d619)"
apply_patch "frameworks/av" "frameworks_av_zero_init_audio_ports_patches.patch" "audiopolicy: zero-initialize audio_port_v7/audio_patch buffers and speaker_layout_channel_mask (CWE-908)" || { return 1 2>/dev/null || exit 1; }
apply_patch "frameworks/av" "frameworks_av_service_singleton_dead_binder_recovery.patch" "audioclient: invalidate dead ServiceSingleton binders when linkToDeath fails or pingBinder fails on DEAD_OBJECT" || { return 1 2>/dev/null || exit 1; }

apply_patch "hardware/qcom-caf/sm8350/audio" "hardware_qcom_caf_sm8350_audio_spkr_prot_thermalclient_soname.patch" "audio HAL spkr_prot_init(): dlopen libthermalclient.so by soname instead of the fixed /vendor/lib path, so a 64-bit libspkrprot finds the lib64 copy"
apply_patch "hardware/qcom-caf/sm8350/audio" "hardware_qcom_caf_sm8350_audio_close_pcm_on_failed_start.patch" "audio HAL start_output_stream(): close out->pcm when the start fails after the PCM was opened, so the next start does not find the device busy"
apply_patch "hardware/qcom-caf/sm8350/audio" "hardware_qcom_caf_sm8350_audio_spatializer_stream_hifi_usecase.patch" "audio HAL adev_open_output_stream(): an output opened FAST|DEEP_BUFFER (what libaudiohal sends for the spatializer stream to HALs below 7.1) takes the hifi usecase instead of the low-latency one the primary output holds"
apply_patch "hardware/qcom-caf/sm8350/audio" "hardware_qcom_caf_sm8350_audio_a2dp_no_speaker_fallback.patch" "audio HAL: do not route A2DP streams to speaker during disconnect or device switch" || { return 1 2>/dev/null || exit 1; }

# Apply AIDL Bluetooth Audio A2DP offload & aptX Adaptive + LHDC patches
apply_patch "hardware/interfaces" "hardware_interfaces_bt_audio_aptx_adaptive.patch" "bluetooth/audio: advertise and validate A2DP aptX Adaptive offload capabilities" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/interfaces" "hardware_interfaces_bt_audio_session_validation.patch" "bluetooth/audio: deduplicate session audio config validation helper" || { return 1 2>/dev/null || exit 1; }
apply_patch "packages/modules/Bluetooth" "packages_modules_bluetooth_aidl_aptx_adaptive.patch" "Bluetooth: use AOSP AIDL A2DP offload with aptX Adaptive, VBR AAC MTU clamp, LDAC ABR cap, and dual-sharing fallback" || { return 1 2>/dev/null || exit 1; }
apply_patch "packages/modules/Bluetooth" "packages_modules_bluetooth_lhdc_v3_v5.patch" "Bluetooth: add LHDC v3/v4 and v5 software codecs with 2-slot Audio Sharing" || { return 1 2>/dev/null || exit 1; }

# Apply Singularity Settings & Health HAL suspend audit fixes
apply_patch "packages/apps/Singularity" "packages_apps_singularity_playintegrityfix_lifecycle_safety.patch" "PlayIntegrityFix: guard coroutines and UI updates against detached fragment lifecycle"
apply_patch "vendor/qcom/opensource/healthd-ext" "vendor_qcom_opensource_healthd_ext_disable_periodic_chores_slow.patch" "healthd-ext: disarm periodic 10-minute timerfd alarm in suspend on battery"

# Apply OSS HWC, UDFPS, Gralloc, and HDR Night Light bypass display patches
apply_patch "hardware/qcom-caf/sm8350/display" "hardware_qcom_caf_sm8350_display_gralloc_rgba8888_ubwc_modifier.patch" "gralloc: set DRM_FORMAT_MOD_QCOM_COMPRESSED for UBWC RGBA_8888 in GetDRMFormat" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/qcom-caf/sm8350/display" "hardware_qcom_caf_sm8350_display_gralloc_yv12_gpu_align.patch" "gralloc: align YV12 GPU width to 2x GPU pixel alignment for Adreno Vulkan chroma pitch" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/qcom-caf/sm8350/display" "hardware_qcom_caf_sm8350_display_mapper_extensions_interlaced_default.patch" "gralloc: default unset interlaced metadata to false in QtiMapperExtensions and fix getMetadataBlob sizing" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/qcom-caf/sm8350/display" "hardware_qcom_caf_sm8350_display_oplus_udfps_plane_cust.patch" "display: wire Oplus PLANE_CUST property for UDFPS pressed layer so SDE places dimlayer below dot and emits UI_READY" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/qcom-caf/sm8350/display" "hardware_qcom_caf_sm8350_display_gralloc_unknown_dataspace_and_uclamp.patch" "gralloc: skip unknown dataspace metadata overwrite and run allocator on ProcessCapacityHigh HighPerformance" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/qcom-caf/sm8350/display" "hardware_qcom_caf_sm8350_display_qssi14_fixes_and_uclamp.patch" "display: cherry-pick QSSI14 SDM/HWC/composer stability fixes and high-perf uclamp profile" || { return 1 2>/dev/null || exit 1; }
apply_patch "hardware/qcom-caf/sm8350/display" "hardware_qcom_caf_sm8350_display_hdr_night_light_bypass.patch" "composer: bypass Night Light PCC during HDR STC playback and fall back sRGB/Native HDR to DISPLAY_P3" || { return 1 2>/dev/null || exit 1; }



# Apply vendor media & debloat patches
if [ -f "${TOP_DIR}/vendor/oplus/media/vendorscript.sh" ]; then
    bash "${TOP_DIR}/vendor/oplus/media/vendorscript.sh"
fi
