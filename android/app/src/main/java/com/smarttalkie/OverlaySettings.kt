package com.smarttalkie

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
internal fun OverlaySettingsEntry(options: OverlayOptions, permissions: OverlaySettingsPermissions, onSettings: () -> Unit) {
    Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            OverlaySettingsEnableSwitch(options, permissions, "overlay_switch")
            Text("在允许显示的其他应用上按住回复。开启需麦克风和系统悬浮权限，并会开启收听。",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = onSettings, modifier = Modifier.testTag("overlay_settings").heightIn(min = 48.dp),
                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 8.dp)) { Text("桌面悬浮按钮设置") }
            OverlaySettingsPermissionStatus(permissions)
        }
    }
}

@Composable
private fun OverlaySettingsEnableSwitch(options: OverlayOptions, permissions: OverlaySettingsPermissions, tag: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 12.dp)) {
            Text("桌面悬浮按钮", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text(if (permissions.pending) "等待权限确认，尚未开启" else if (options.enabled) "已开启 · 停止收听时隐藏" else "已关闭 · 默认关闭",
                fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = options.enabled, onCheckedChange = { if (it) permissions.enable() else permissions.disable() },
            enabled = !permissions.pending, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag(tag).semantics {
                contentDescription = "桌面悬浮按钮"
                stateDescription = if (permissions.pending) "等待权限确认，关闭" else if (options.enabled) "开启" else "关闭"
            })
    }
}

@Composable
private fun OverlaySettingsPermissionStatus(permissions: OverlaySettingsPermissions) {
    if (permissions.message.isNotEmpty()) Text(permissions.message,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (permissions.pending) TextButton(onClick = permissions::cancel, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_cancel_enable")) {
        Text("取消本次开启")
    }
}

@Composable
@OptIn(ExperimentalComposeUiApi::class)
internal fun OverlaySettingsDialog(
    options: OverlayOptions,
    permissions: OverlaySettingsPermissions,
    onOptionsChange: (OverlayOptions) -> Unit,
    onResetPosition: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text("桌面悬浮按钮设置", modifier = Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OverlaySettingsEnableSwitch(options, permissions, "overlay_settings_switch")
                Text("主动开启时，依次确认麦克风和“显示在其他应用上层”权限。拒绝或取消保持关闭，不影响收听；允许后自动开启收听。", fontSize = 14.sp)
                OverlaySettingsPermissionStatus(permissions)
                HorizontalDivider()
                Text("按钮大小", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
                Column(Modifier.selectableGroup()) {
                    OverlaySize.entries.forEach { size ->
                        val label = when (size) { OverlaySize.SMALL -> "小"; OverlaySize.MEDIUM -> "中（默认）"; OverlaySize.LARGE -> "大" }
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .testTag("overlay_size_${size.name.lowercase()}")
                            .selectable(selected = options.size == size, role = Role.RadioButton,
                                onClick = { onOptionsChange(options.copy(size = size)) }), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = options.size == size, onClick = null)
                            Text(label, Modifier.padding(start = 12.dp), fontSize = 14.sp)
                        }
                    }
                }
                Text("中档：手机 56 dp，平板 64 dp。", fontSize = 12.sp)
                Text("空闲不透明度：${(options.idleOpacity * 100).roundToInt()}%", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Slider(value = options.idleOpacity.coerceIn(.1f, 1f), onValueChange = { onOptionsChange(options.copy(idleOpacity = it)) },
                    valueRange = .1f..1f, steps = 17,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("overlay_idle_opacity").semantics {
                        contentDescription = "空闲不透明度"
                        stateDescription = "${(options.idleOpacity * 100).roundToInt()}%，默认 50%"
                    })
                Text("空闲 3 秒后淡化，默认 50%。第一次触摸即可操作，交互和讲话时全亮。", fontSize = 12.sp)
                OverlaySettingsOption("吸附屏幕边缘", "默认开启，拖动后吸附最近的左侧或右侧。", options.snap, "overlay_snap") {
                    onOptionsChange(options.copy(snap = it))
                }
                OverlaySettingsOption("振动反馈", "默认开启，获准后振动提示；关闭后仍需等待获准提示。", options.vibrate, "overlay_vibrate") {
                    onOptionsChange(options.copy(vibrate = it))
                }
                TextButton(onClick = onResetPosition, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_reset_position")) { Text("重置按钮位置") }
                Text("恢复右下方默认位置，同时清除横屏和竖屏的位置记录。偏好仅存本机，修改立即生效，不会开启按钮或收听。", fontSize = 12.sp)
                HorizontalDivider()
                Text("使用说明", fontWeight = FontWeight.SemiBold, fontSize = 16.sp, modifier = Modifier.semantics { heading() })
                Text("轻触不会发言。原地按满 150 毫秒后申请话权，获准后再说话，每次最长 60 秒。其他人讲话时只提示忙音，不排队。松手、移出、取消或中断会立即停麦；恢复后需重新按住。", fontSize = 14.sp)
                Text("按住未到阈值时移动可拖动按钮，整次不发言。拖到底部关闭区并松手可关闭按钮，保留收听。", fontSize = 14.sp)
                Text("仅在已登录、正在收听、亮屏且解锁时显示。应用内、锁屏或熄屏时隐藏；停止收听保留偏好，再次主动收听时恢复。开机或进程重建不会自动收听。退出或账号失效会移除按钮。", fontSize = 14.sp)
                Text("系统或敏感页面可能隐藏按钮，系统限制发言时请回到应用。来电等音频中断结束后只恢复收听。", fontSize = 14.sp)
                Text("绿色麦克风：可发言；琥珀色动画：申请中；红色倒计时：自己讲话，最后 5 秒强调；蓝色波形：其他人讲话；灰色：无人收听；灰色离线标记：断线。", fontSize = 14.sp)
                Text("悬浮按钮和读屏说明不显示讲话人。主页面仍显示家庭成员。不保存录音。", fontSize = 14.sp)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_settings_done")) { Text("完成") } }
    )
}

@Composable
private fun OverlaySettingsOption(title: String, description: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f).padding(end = 12.dp), fontSize = 16.sp)
            Switch(checked = checked, onCheckedChange = onChange,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag(tag).semantics { contentDescription = title })
        }
        Text(description, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
