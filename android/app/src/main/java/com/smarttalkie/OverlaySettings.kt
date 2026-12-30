package com.smarttalkie

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

@Composable
internal fun OverlaySettingsEntry(options: OverlayOptions, permissions: OverlaySettingsPermissions, onSettings: () -> Unit) {
    UiBlock {
        OverlayEnable(options, permissions, "overlay_switch")
        UiLine("桌面悬浮按钮", "设置", onSettings, "overlay_settings")
        OverlayPermissionStatus(permissions)
    }
}

@Composable
private fun OverlayEnable(options: OverlayOptions, permissions: OverlaySettingsPermissions, tag: String) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (permissions.pending) "等待权限确认" else "悬浮按钮", Modifier.weight(1f), fontSize = 16.sp)
        Switch(options.enabled, onCheckedChange = { if (it) permissions.enable() else permissions.disable() }, enabled = !permissions.pending,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag(tag).semantics {
                contentDescription = "桌面悬浮按钮"
                stateDescription = if (permissions.pending) "等待权限确认，关闭" else if (options.enabled) "开启" else "关闭"
            })
    }
}

@Composable
private fun OverlayPermissionStatus(permissions: OverlaySettingsPermissions) {
    if (permissions.message.isNotEmpty()) Text(conciseNotice(permissions.message) ?: permissions.message,
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (permissions.pending) TextButton(onClick = permissions::cancel, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_cancel_enable")) { Text("取消本次开启") }
    if (permissions.microphoneBlocked) TextButton(onClick = permissions.openMicrophoneSettings, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_microphone_settings")) { Text("去系统设置开启麦克风") }
}

@Composable
internal fun OverlaySettingsDialog(options: OverlayOptions, permissions: OverlaySettingsPermissions,
    onOptionsChange: (OverlayOptions) -> Unit, onResetPosition: () -> Unit, onDismiss: () -> Unit, onBack: (() -> Unit)? = null) {
    TalkieSheet("桌面悬浮按钮", onDismiss, onBack, footer = {
        TextButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("overlay_settings_done")) { Text("完成") }
    }) {
        val bubble = when (options.size) { OverlaySize.SMALL -> 48; OverlaySize.MEDIUM -> 56; OverlaySize.LARGE -> 64 }
        Box(Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(20.dp))
            .background(Brush.linearGradient(listOf(MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.surfaceVariant))), contentAlignment = Alignment.Center) {
            Box(Modifier.size(bubble.dp).background(Color(0xFF078A5D).copy(alpha = options.idleOpacity), CircleShape), contentAlignment = Alignment.Center) { TalkieIcon("mic", Modifier.size((bubble * .58f).dp), Color.White.copy(alpha = options.idleOpacity)) }
        }
        UiBlock { OverlayEnable(options, permissions, "overlay_settings_switch") }
        OverlayPermissionStatus(permissions)
        UiBlock {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("大小", Modifier.weight(1f), fontSize = 16.sp)
                Row(Modifier.selectableGroup().clip(RoundedCornerShape(12.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(3.dp)) {
                    OverlaySize.entries.forEach { size ->
                        val selected = options.size == size
                        Box(Modifier.heightIn(min = 48.dp).widthIn(min = 48.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (selected) MaterialTheme.colorScheme.surface else Color.Transparent)
                            .testTag("overlay_size_${size.name.lowercase()}").selectable(selected, role = Role.RadioButton, onClick = { onOptionsChange(options.copy(size = size)) }), contentAlignment = Alignment.Center) {
                            Text(when(size) { OverlaySize.SMALL -> "小"; OverlaySize.MEDIUM -> "中"; OverlaySize.LARGE -> "大" }, color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface, fontWeight = if(selected) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("空闲不透明度", fontSize = 16.sp); Text("${(options.idleOpacity * 100).roundToInt()}%", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Slider(options.idleOpacity.coerceIn(.1f, 1f), onValueChange = { onOptionsChange(options.copy(idleOpacity = it)) },
                valueRange = .1f..1f, steps = 17, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("overlay_idle_opacity").semantics { contentDescription = "空闲不透明度"; stateDescription = "${(options.idleOpacity * 100).roundToInt()}%" })
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            OverlayOption("自动吸边", options.snap, "overlay_snap") { onOptionsChange(options.copy(snap = it)) }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            OverlayOption("发言振动", options.vibrate, "overlay_vibrate") { onOptionsChange(options.copy(vibrate = it)) }
        }
        FilledTonalButton(onClick = onResetPosition, modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).testTag("overlay_reset_position"), shape = RoundedCornerShape(16.dp)) { Text("重置位置") }
    }
}

@Composable
private fun OverlayOption(title: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 58.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 16.sp)
        Switch(checked, onCheckedChange = onChange, modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag(tag).semantics { contentDescription = title })
    }
}
