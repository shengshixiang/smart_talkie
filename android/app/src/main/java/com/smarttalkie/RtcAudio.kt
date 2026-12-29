package com.smarttalkie

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.webrtc.*
import org.webrtc.audio.JavaAudioDeviceModule

/** Native recording is disabled before adding any audio sender, not merely RTP-muted.
 * Every callback is marshalled to the owner dispatcher; owner rejects stale engines.
 */
class RtcAudio(
    context: Context,
    private val offer: (String) -> Unit,
    private val candidate: (IceCandidate?) -> Unit,
    private val ready: (Boolean) -> Unit,
    private val failed: () -> Unit,
    private val reported: (Long, Long) -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var closed = false
    private val localIce = IceRound<IceCandidate>({ "${it.sdpMid}:${it.sdpMLineIndex}:${it.sdp}" }, candidate)
    private val remoteIce = IceRound<IceCandidate>({ "${it.sdpMid}:${it.sdpMLineIndex}:${it.sdp}" }) { c ->
        // Android's native API accepts concrete candidates, not the browser null EOC form.
        // Keep EOC as a terminal signaling boundary; never pass a fake empty native candidate.
        if (c != null) addRemote(c)
    }
    private val factory: PeerConnectionFactory
    private val source: AudioSource
    private val track: AudioTrack
    private val pc: PeerConnection
    private var capture = false

    init {
        val adm = JavaAudioDeviceModule.builder(context.applicationContext)
            .setAudioRecordStateCallback(object : JavaAudioDeviceModule.AudioRecordStateCallback {
                override fun onWebRtcAudioRecordStart() { if (BuildConfig.DEBUG) Log.i(TAG, "microphone_started") }
                override fun onWebRtcAudioRecordStop() { if (BuildConfig.DEBUG) Log.i(TAG, "microphone_stopped") }
            }).setAudioRecordErrorCallback(object : JavaAudioDeviceModule.AudioRecordErrorCallback {
                override fun onWebRtcAudioRecordInitError(s: String) = postFailure()
                override fun onWebRtcAudioRecordStartError(c: JavaAudioDeviceModule.AudioRecordStartErrorCode, s: String) = postFailure()
                override fun onWebRtcAudioRecordError(s: String) = postFailure()
            }).createAudioDeviceModule()
        factory = PeerConnectionFactory.builder().setAudioDeviceModule(adm).createPeerConnectionFactory()
        adm.release()
        val config = PeerConnection.RTCConfiguration(emptyList()).apply {
            sdpSemantics = PeerConnection.SdpSemantics.UNIFIED_PLAN
            continualGatheringPolicy = PeerConnection.ContinualGatheringPolicy.GATHER_ONCE
            tcpCandidatePolicy = PeerConnection.TcpCandidatePolicy.ENABLED
        }
        pc = checkNotNull(factory.createPeerConnection(config, object : PeerConnection.Observer {
            override fun onSignalingChange(s: PeerConnection.SignalingState) { }
            override fun onIceConnectionChange(s: PeerConnection.IceConnectionState) {
                if (s == PeerConnection.IceConnectionState.DISCONNECTED || s == PeerConnection.IceConnectionState.FAILED) {
                    handler.post { if (!closed) { ready(false); failed() } }
                }
            }
            override fun onConnectionChange(s: PeerConnection.PeerConnectionState) {
                handler.post { if (!closed) ready(s == PeerConnection.PeerConnectionState.CONNECTED) }
            }
            override fun onIceConnectionReceivingChange(receiving: Boolean) { }
            override fun onIceGatheringChange(s: PeerConnection.IceGatheringState) { handler.post {
                if (!closed && s == PeerConnection.IceGatheringState.COMPLETE) {
                    localIce.accept(null)
                }
            } }
            override fun onIceCandidate(c: IceCandidate) { handler.post {
                if (!closed) {
                    if (localIce.accept(c) == IceRound.Result.LIMIT) failed()
                }
            } }
            override fun onIceCandidatesRemoved(c: Array<out IceCandidate>) { }
            override fun onAddStream(stream: MediaStream) { }
            override fun onRemoveStream(stream: MediaStream) { }
            override fun onDataChannel(channel: DataChannel) { }
            override fun onRenegotiationNeeded() { }
            override fun onAddTrack(receiver: RtpReceiver, streams: Array<out MediaStream>) {
                (receiver.track() as? AudioTrack)?.setEnabled(true)
            }
        }))
        pc.setAudioRecording(false)
        pc.setAudioPlayout(true)
        source = factory.createAudioSource(MediaConstraints().apply {
            mandatory.add(MediaConstraints.KeyValuePair("googEchoCancellation", "true"))
            mandatory.add(MediaConstraints.KeyValuePair("googNoiseSuppression", "true"))
        })
        track = factory.createAudioTrack("talkie-audio", source).apply { setEnabled(false) }
        val sender = pc.addTrack(track, listOf("talkie"))
        val parameters = sender.parameters
        parameters.encodings.forEach { it.maxBitrateBps = 20_000 }
        sender.setParameters(parameters)
    }

    fun negotiate() {
        pc.createOffer(object : Sdp() {
            override fun onCreateSuccess(sdp: SessionDescription) {
                handler.post {
                    if (closed) return@post
                    val description = SessionDescription(sdp.type, opus(sdp.description))
                    pc.setLocalDescription(object : Sdp() {
                        override fun onSetSuccess() { handler.post { if (!closed) {
                            offer(description.description)
                            localIce.ready()
                        } } }
                        override fun onSetFailure(s: String) = postFailure()
                    }, description)
                }
            }
            override fun onCreateFailure(s: String) = postFailure()
        }, MediaConstraints())
    }
    fun answer(sdp: String) {
        if (closed) return
        pc.setRemoteDescription(object : Sdp() {
            override fun onSetSuccess() { handler.post {
                if (!closed) remoteIce.ready()
            } }
            override fun onSetFailure(s: String) = postFailure()
        }, SessionDescription(SessionDescription.Type.ANSWER, sdp))
    }
    fun remoteCandidate(c: IceCandidate?) {
        if (closed) return
        if (remoteIce.accept(c) == IceRound.Result.LIMIT) failed()
    }
    private fun addRemote(c: IceCandidate) { if (!pc.addIceCandidate(c)) postFailure() }
    fun setCapture(enabled: Boolean) {
        if (closed || capture == enabled) return
        if (enabled) {
            track.setEnabled(true)
            pc.setAudioRecording(true)
        } else {
            pc.setAudioRecording(false)
            track.setEnabled(false)
        }
        capture = enabled
    }
    fun setPlayout(enabled: Boolean) { if (!closed) pc.setAudioPlayout(enabled) }
    fun stats(connection: String) {
        if (closed) return
        pc.getStats { report ->
            var sent = 0L; var received = 0L
            report.statsMap.values.forEach { stat ->
                val m = stat.members
                if (m["kind"] == "audio" || m["mediaType"] == "audio") {
                    if (stat.type == "outbound-rtp") sent += (m["packetsSent"] as? Number)?.toLong() ?: 0
                    if (stat.type == "inbound-rtp") received += (m["packetsReceived"] as? Number)?.toLong() ?: 0
                }
            }
            handler.post { if (!closed) {
                reported(sent, received)
                if (BuildConfig.DEBUG) Log.i(TAG, "connection=$connection rtc=${pc.connectionState().name.lowercase()} packetsSent=$sent packetsReceived=$received micCapturing=$capture")
            } }
        }
    }
    fun close() {
        if (closed) return
        setCapture(false); closed = true
        pc.close(); pc.dispose(); track.dispose(); source.dispose(); factory.dispose()
        localIce.close(); remoteIce.close()
    }
    private fun postFailure() { handler.post { if (!closed) failed() } }
    private open class Sdp : SdpObserver {
        override fun onCreateSuccess(s: SessionDescription) { }
        override fun onSetSuccess() { }
        override fun onCreateFailure(s: String) { }
        override fun onSetFailure(s: String) { }
    }
    companion object {
        const val TAG = "SmartTalkieRTC"
        private fun opus(sdp: String): String {
            val pt = Regex("a=rtpmap:(\\d+) opus/48000", RegexOption.IGNORE_CASE).find(sdp)?.groupValues?.get(1) ?: return sdp
            return sdp.replace(Regex("a=ptime:[^\\r\\n]*\\r?\\n"), "").replace(Regex("a=fmtp:$pt [^\\r\\n]*"),
                "a=fmtp:$pt minptime=20;useinbandfec=1;stereo=0;sprop-stereo=0;maxaveragebitrate=20000\r\na=ptime:20")
        }
    }
}
