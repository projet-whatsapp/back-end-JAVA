package com.whatsapp.server;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * In-memory state of one audio/video call.
 * The room manages signaling membership only; it does not transport media.
 */
public final class CallRoom {

    public enum CallType {
        AUDIO,
        VIDEO
    }

    public enum CallStatus {
        RINGING,
        ACTIVE,
        ENDED
    }

    public enum ParticipantStatus {
        INVITED,
        JOINED,
        DECLINED,
        LEFT
    }

    private final String callId;
    private final long creatorId;
    private final CallType callType;
    private final Long groupId;
    private final Map<Long, ParticipantStatus> participants = new LinkedHashMap<>();
    private volatile CallStatus status = CallStatus.RINGING;

    public CallRoom(long creatorId, CallType callType, Long groupId) {
        if (creatorId <= 0 || callType == null || (groupId != null && groupId <= 0)) {
            throw new IllegalArgumentException("Invalid call parameters.");
        }
        this.callId = UUID.randomUUID().toString();
        this.creatorId = creatorId;
        this.callType = callType;
        this.groupId = groupId;
        participants.put(creatorId, ParticipantStatus.JOINED);
    }

    /** Adds a user as an invitee. Re-inviting the same user is rejected. */
    public synchronized void addParticipant(long userId) {
        ensureNotEnded();
        if (userId <= 0 || participants.containsKey(userId)) {
            throw new IllegalArgumentException("Invalid or duplicate participant.");
        }
        participants.put(userId, ParticipantStatus.INVITED);
    }

    /** Marks an invited participant as having accepted the call. */
    public synchronized void activateParticipant(long userId) {
        ensureNotEnded();
        ParticipantStatus current = participants.get(userId);
        if (current != ParticipantStatus.INVITED) {
            throw new IllegalArgumentException("User has no pending invitation for this call.");
        }
        participants.put(userId, ParticipantStatus.JOINED);
        status = CallStatus.ACTIVE;
    }

    /** Marks an invitation as declined without pretending the user joined. */
    public synchronized void declineParticipant(long userId) {
        ensureNotEnded();
        ParticipantStatus current = participants.get(userId);
        if (current != ParticipantStatus.INVITED) {
            throw new IllegalArgumentException("User has no pending invitation for this call.");
        }
        participants.put(userId, ParticipantStatus.DECLINED);
    }

    /** Removes a participant who left the room. */
    public synchronized void removeParticipant(long userId) {
        ParticipantStatus current = participants.get(userId);
        if (current == null || current == ParticipantStatus.DECLINED || current == ParticipantStatus.LEFT) {
            throw new IllegalArgumentException("User is not an active participant of this call.");
        }
        participants.put(userId, ParticipantStatus.LEFT);
        if (getJoinedParticipants().isEmpty()) {
            status = CallStatus.ENDED;
        }
    }

    /** Ends the complete call and prevents further membership changes. */
    public synchronized void end() {
        status = CallStatus.ENDED;
        participants.replaceAll((userId, participantStatus) ->
                participantStatus == ParticipantStatus.DECLINED
                        ? ParticipantStatus.DECLINED : ParticipantStatus.LEFT);
    }

    public synchronized void activate() {
        ensureNotEnded();
        if (getJoinedParticipants().size() < 2) {
            throw new IllegalStateException("At least two participants must join before the call becomes active.");
        }
        status = CallStatus.ACTIVE;
    }

    public synchronized boolean containsParticipant(long userId) {
        ParticipantStatus participantStatus = participants.get(userId);
        return participantStatus == ParticipantStatus.INVITED
                || participantStatus == ParticipantStatus.JOINED;
    }

    public synchronized boolean isJoined(long userId) {
        return participants.get(userId) == ParticipantStatus.JOINED;
    }

    public synchronized boolean isInvited(long userId) {
        return participants.get(userId) == ParticipantStatus.INVITED;
    }

    public synchronized Set<Long> getParticipants() {
        return Set.copyOf(participants.keySet());
    }

    public synchronized Set<Long> getJoinedParticipants() {
        return participants.entrySet().stream()
                .filter(entry -> entry.getValue() == ParticipantStatus.JOINED)
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public synchronized Set<Long> getInvitedParticipants() {
        return participants.entrySet().stream()
                .filter(entry -> entry.getValue() == ParticipantStatus.INVITED)
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public synchronized ParticipantStatus getParticipantStatus(long userId) {
        return participants.get(userId);
    }

    private void ensureNotEnded() {
        if (status == CallStatus.ENDED) {
            throw new IllegalStateException("Call has already ended.");
        }
    }

    public String getCallId() { return callId; }
    public long getCreatorId() { return creatorId; }
    public CallType getCallType() { return callType; }
    public Long getGroupId() { return groupId; }
    public CallStatus getStatus() { return status; }
}
