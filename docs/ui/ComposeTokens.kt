// Design reference only. Copy into the Android UI module and set its package.
// Requires the host project's Compose dependencies; this file is not integrated or compiled here.
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object TalkieColors {
    val Canvas = Color(0xFFF4F5F0)
    val Surface = Color(0xFFFFFFFF)
    val Ink = Color(0xFF20392F)
    val Muted = Color(0xFF586C62)
    val Outline = Color(0xFFDBE3DC)
    val Ready = Color(0xFF236746)
    val ReadyContainer = Color(0xFFE9F1E8)
    val Waiting = Color(0xFF805315)
    val WaitingContainer = Color(0xFFFFF2D6)
    val Receiving = Color(0xFF245A87)
    val ReceivingContainer = Color(0xFFE8F1FA)
    val Speaking = Color(0xFFAD3E35)
    val SpeakingContainer = Color(0xFFFBE9E5)
    val Focus = Color(0xFF1C659F)
}

object TalkieDimensions {
    val PagePadding = 24.dp
    val CompactPadding = 16.dp
    val TouchTarget = 48.dp
    val InputMinHeight = 56.dp
    val PttDiameter = 200.dp
    val PttCompactDiameter = 176.dp
    val PttOuterRing = 224.dp
    val CardRadius = 16.dp
    val DialogRadius = 24.dp
    val FieldRadius = 12.dp
    val FocusStroke = 3.dp
    val SpaceXs = 4.dp
    val SpaceSm = 8.dp
    val SpaceMd = 12.dp
    val SpaceLg = 16.dp
    val SpaceXl = 24.dp
    val SpaceXxl = 32.dp
}

object TalkieTypography {
    val Title = TextStyle(fontSize = 24.sp, lineHeight = 32.sp, fontWeight = FontWeight.SemiBold)
    val State = Title
    val Ptt = Title
    val Body = TextStyle(fontSize = 16.sp, lineHeight = 24.sp)
    val Supporting = TextStyle(fontSize = 14.sp, lineHeight = 20.sp)
    val Compact = TextStyle(fontSize = 12.sp, lineHeight = 18.sp)
}
