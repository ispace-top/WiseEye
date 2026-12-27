package top.ispace.wiseeye.keepalive

import android.app.admin.DeviceAdminReceiver

/**
 * 唯一用途：推流期间通过 DevicePolicyManager.lockNow() 一键熄屏。
 * 需要用户在系统设备管理员页面明确授权，可随时在系统设置中撤销。
 */
class WiseEyeDeviceAdmin : DeviceAdminReceiver()
