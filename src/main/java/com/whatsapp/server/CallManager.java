package com.whatsapp.server;

import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.ArrayList;
import java.util.concurrent.ConcurrentHashMap;

/** Coordinates call rooms and validates call lifecycle operations. */
public final class CallManager {

    private final Map<String, CallRoom> calls = new ConcurrentHashMap<>();

    public synchronized CallRoom createCall(long creatorId, long receiverId, CallRoom.CallType type) {
        if (creatorId <= 0 || receiverId <= 0 || creatorId == receiverId) {
            throw new IllegalArgumentException("A valid caller and a different receiver are required.");
        }
        if (isUserBusy(creatorId) || isUserBusy(receiverId)) {
            throw new IllegalStateException("The caller or receiver is already in a call.");
        }
        CallRoom room = new CallRoom(creatorId, type, null);
        room.addParticipant(receiverId);
        calls.put(room.getCallId(), room);
        return room;
    }

    /** Creates a group call room; the creator is joined and invitees start pending. */
    public synchronized CallRoom createGroupCall(long creatorId, long groupId, CallRoom.CallType type, Set<Long> invitees) {
        if (groupId <= 0 || invitees == null || invitees.isEmpty()) {
            throw new IllegalArgumentException("A group and at least one invitee are required.");
        }
        if (isUserBusy(creatorId)) {
            throw new IllegalStateException("The caller is already in a call.");
        }
        CallRoom room = new CallRoom(creatorId, type, groupId);
        for (Long inviteeId : invitees) {
            if (inviteeId == null || inviteeId <= 0 || inviteeId == creatorId) {
                throw new IllegalArgumentException("Invalid group call invitee.");
            }
            if (isUserBusy(inviteeId)) {
                throw new IllegalStateException("A group call invitee is already in a call.");
            }
            room.addParticipant(inviteeId);
        }
        calls.put(room.getCallId(), room);
        return room;
    }

    public CallRoom getCall(String callId) {
        return callId == null ? null : calls.get(callId);
    }

    /**
     * Result of a membership change, captured atomically with the change itself.
     *
     * @param room       the affected room
     * @param ended      true when the whole call is over
     * @param recipients users still concerned (ringing or joined), to be notified
     * @param peers      for a join: users already in the call, the newcomer must connect to each
     */
    public record Outcome(CallRoom room, boolean ended, Set<Long> recipients, Set<Long> peers) { }

    public synchronized Outcome join(String callId, long userId) {
        CallRoom room = requireCall(callId);
        room.activateParticipant(userId);
        Set<Long> peers = new HashSet<>(room.getJoinedParticipants());
        peers.remove(userId);
        return new Outcome(room, false, activeUsersExcept(room, userId), Set.copyOf(peers));
    }

    public synchronized CallRoom acceptCall(String callId, long userId) {
        return join(callId, userId).room();
    }

    /**
     * Only an invitee may reject. A rejection ends a direct call. A group call only ends
     * when nobody is ringing any more and nobody ever joined the creator.
     */
    public synchronized Outcome decline(String callId, long userId) {
        CallRoom room = requireCall(callId);
        if (!room.isInvited(userId)) {
            throw new IllegalArgumentException("Only an invited participant can reject this call.");
        }
        Set<Long> recipients = activeUsersExcept(room, userId);
        room.declineParticipant(userId);
        boolean ended = room.getGroupId() == null
                || room.getStatus() == CallRoom.CallStatus.RINGING
                && room.getInvitedParticipants().isEmpty();
        if (ended) {
            close(room);
        }
        return new Outcome(room, ended, recipients, Set.of());
    }

    public synchronized CallRoom rejectCall(String callId, long userId) {
        return decline(callId, userId).room();
    }

    /**
     * Ending a direct call ends it for both users. Leaving a group call removes only that
     * user (creator included); the room ends once nobody is joined.
     */
    public synchronized Outcome leave(String callId, long userId) {
        CallRoom room = requireCall(callId);
        if (!room.isJoined(userId)) {
            throw new IllegalArgumentException("Only a joined participant can end or leave this call.");
        }
        Set<Long> recipients = activeUsersExcept(room, userId);
        boolean ended = room.getGroupId() == null;
        if (!ended) {
            room.removeParticipant(userId);
            ended = room.getJoinedParticipants().isEmpty();
        }
        if (ended) {
            close(room);
        }
        return new Outcome(room, ended, recipients, Set.of());
    }

    public synchronized void endCall(String callId, long userId) {
        leave(callId, userId);
    }

    /** Only the group call creator may invite additional participants. */
    public synchronized CallRoom addParticipant(String callId, long requesterId, long userId) {
        CallRoom room = requireCall(callId);
        if (room.getGroupId() == null || requesterId != room.getCreatorId()) {
            throw new IllegalArgumentException("Only the creator of a group call can invite participants.");
        }
        if (isUserBusy(userId)) {
            throw new IllegalStateException("The user is already in a call.");
        }
        room.addParticipant(userId);
        return room;
    }

    /** A participant may leave themselves; the creator may remove another participant. */
    public synchronized void removeParticipant(String callId, long requesterId, long userId) {
        CallRoom room = requireCall(callId);
        if (requesterId != userId && requesterId != room.getCreatorId()) {
            throw new IllegalArgumentException("You are not allowed to remove this participant.");
        }
        room.removeParticipant(userId);
        if (room.getStatus() == CallRoom.CallStatus.ENDED) {
            calls.remove(callId, room);
        }
    }

    /** Cleans up calls when a socket disconnects or a user signs out. */
    public synchronized List<Outcome> removeUserFromAllCalls(long userId) {
        List<Outcome> outcomes = new ArrayList<>();
        for (CallRoom room : getCallsForUser(userId)) {
            outcomes.add(room.isJoined(userId)
                    ? leave(room.getCallId(), userId)
                    : decline(room.getCallId(), userId));
        }
        return outcomes;
    }

    public Set<Long> getParticipants(String callId) {
        return requireCall(callId).getParticipants();
    }

    public int getActiveCallCount() {
        return calls.size();
    }

    /** A ringing invitation also makes a user busy. */
    public synchronized boolean isUserBusy(long userId) {
        return calls.values().stream().anyMatch(room -> room.containsParticipant(userId));
    }

    public synchronized List<CallRoom> getCallsForUser(long userId) {
        List<CallRoom> result = new ArrayList<>();
        for (CallRoom room : calls.values()) {
            if (room.containsParticipant(userId)) {
                result.add(room);
            }
        }
        return List.copyOf(result);
    }

    private void close(CallRoom room) {
        room.end();
        calls.remove(room.getCallId(), room);
    }

    private static Set<Long> activeUsersExcept(CallRoom room, long userId) {
        Set<Long> users = new HashSet<>(room.getJoinedParticipants());
        users.addAll(room.getInvitedParticipants());
        users.remove(userId);
        return Set.copyOf(users);
    }

    private CallRoom requireCall(String callId) {
        CallRoom room = getCall(callId);
        if (room == null || room.getStatus() == CallRoom.CallStatus.ENDED) {
            throw new IllegalArgumentException("Call not found or already ended.");
        }
        return room;
    }
}
