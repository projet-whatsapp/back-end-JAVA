package com.whatsapp.media;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.whatsapp.protocol.Protocol;
import com.whatsapp.server.CallManager;
import com.whatsapp.server.CallRoom;
import com.whatsapp.server.ClientManager;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Routes WebRTC SDP/ICE negotiation messages; media itself remains peer-to-peer. */
public final class WebRtcSignaling {

    private final CallManager callManager;
    private final ClientManager clientManager;

    public WebRtcSignaling(CallManager callManager, ClientManager clientManager) {
        this.callManager = Objects.requireNonNull(callManager);
        this.clientManager = Objects.requireNonNull(clientManager);
    }

    public void relaySignal(
            long senderId,
            long targetUserId,
            String callId,
            String signalType,
            JsonElement signalData
    ) {
        if (senderId <= 0 || targetUserId <= 0 || senderId == targetUserId) {
            throw new IllegalArgumentException("Invalid signaling participants.");
        }
        if (callId == null || callId.isBlank()) {
            throw new IllegalArgumentException("callId is required.");
        }

        String normalizedType = signalType == null
                ? ""
                : signalType.trim().toUpperCase(Locale.ROOT);

        if (!"OFFER".equals(normalizedType)
                && !"ANSWER".equals(normalizedType)
                && !"ICE".equals(normalizedType)) {
            throw new IllegalArgumentException("Invalid WebRTC signal type.");
        }

        if (signalData == null || !signalData.isJsonObject()) {
            throw new IllegalArgumentException("Signal data must be a JSON object.");
        }

        // Guard against a mismatch between the outer TCP event and the inner
        // SignalMessage JSON. SDP messages have type=offer/answer; ICE messages
        // carry candidate fields and intentionally have no SDP type property.
        JsonObject data = signalData.getAsJsonObject();
        if ("OFFER".equals(normalizedType) || "ANSWER".equals(normalizedType)) {
            JsonElement innerType = data.get("type");
            if (innerType == null || innerType.isJsonNull()
                    || !normalizedType.equalsIgnoreCase(innerType.getAsString())) {
                throw new IllegalArgumentException(
                        "SDP signal type does not match signalData.type.");
            }
        } else if (!data.has("candidate")) {
            throw new IllegalArgumentException(
                    "ICE signal must contain a candidate field.");
        }

        CallRoom room = callManager.getCall(callId);
        if (room == null || room.getStatus() == CallRoom.CallStatus.ENDED) {
            throw new IllegalArgumentException("Call not found or already ended.");
        }
        if (!room.isJoined(senderId) || !room.isJoined(targetUserId)) {
            throw new IllegalArgumentException(
                    "Both users must have joined this call before exchanging WebRTC signals.");
        }
        if (!room.containsParticipant(senderId) || !room.containsParticipant(targetUserId)) {
            throw new IllegalArgumentException("Signaling participant is not in this call.");
        }

        Map<String, Object> payload = Map.of(
                "callId", callId,
                "senderId", senderId,
                "signalType", normalizedType,
                "signalData", signalData
        );

        boolean delivered = clientManager.sendToUser(
                targetUserId,
                Protocol.Envelope.event("RTC_SIGNAL", payload)
        );
        if (!delivered) {
            throw new IllegalStateException(
                    "The other participant is no longer connected.");
        }
    }
}
