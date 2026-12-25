package com.whatsapp.server;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class CallManagerTest {

    @Test
    void directCallStartsRingingAndBecomesActiveWhenReceiverAccepts() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createCall(10, 20, CallRoom.CallType.AUDIO);

        assertEquals(CallRoom.CallStatus.RINGING, room.getStatus());
        assertTrue(room.isJoined(10));
        assertTrue(room.isInvited(20));
        assertTrue(manager.isUserBusy(10));
        assertTrue(manager.isUserBusy(20));

        manager.acceptCall(room.getCallId(), 20);

        assertEquals(CallRoom.CallStatus.ACTIVE, room.getStatus());
        assertTrue(room.isJoined(20));
        assertFalse(room.isInvited(20));
    }

    @Test
    void onlyInviteeCanRejectAndDirectCallIsRemovedAfterRejection() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createCall(10, 20, CallRoom.CallType.VIDEO);

        assertThrows(IllegalArgumentException.class,
                () -> manager.rejectCall(room.getCallId(), 10));
        manager.rejectCall(room.getCallId(), 20);

        assertEquals(CallRoom.CallStatus.ENDED, room.getStatus());
        assertNull(manager.getCall(room.getCallId()));
        assertFalse(manager.isUserBusy(10));
        assertFalse(manager.isUserBusy(20));
    }

    @Test
    void onlyJoinedParticipantsCanExchangeSignalsOrEndCall() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createCall(10, 20, CallRoom.CallType.AUDIO);

        assertThrows(IllegalArgumentException.class,
                () -> manager.endCall(room.getCallId(), 20));
        manager.acceptCall(room.getCallId(), 20);
        manager.endCall(room.getCallId(), 20);

        assertEquals(CallRoom.CallStatus.ENDED, room.getStatus());
        assertNull(manager.getCall(room.getCallId()));
    }

    @Test
    void bothUsersCanStartANewDirectCallAfterThePreviousOneEnds() {
        CallManager manager = new CallManager();

        CallRoom first = manager.createCall(10, 20, CallRoom.CallType.AUDIO);
        manager.acceptCall(first.getCallId(), 20);
        manager.endCall(first.getCallId(), 10);

        assertNull(manager.getCall(first.getCallId()));
        assertFalse(manager.isUserBusy(10));
        assertFalse(manager.isUserBusy(20));

        CallRoom second = manager.createCall(10, 20, CallRoom.CallType.VIDEO);
        assertNotEquals(first.getCallId(), second.getCallId());
        assertTrue(manager.isUserBusy(10));
        assertTrue(manager.isUserBusy(20));
    }

    @Test
    void bothUsersCanStartANewDirectCallAfterThePreviousOneIsRejected() {
        CallManager manager = new CallManager();

        CallRoom first = manager.createCall(10, 20, CallRoom.CallType.AUDIO);
        manager.rejectCall(first.getCallId(), 20);

        assertNull(manager.getCall(first.getCallId()));
        assertFalse(manager.isUserBusy(10));
        assertFalse(manager.isUserBusy(20));

        CallRoom second = manager.createCall(10, 20, CallRoom.CallType.AUDIO);
        assertNotNull(second);
    }

    @Test
    void groupCallAllowsInviteeToDeclineWithoutEndingRoom() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createGroupCall(10, 99, CallRoom.CallType.VIDEO, Set.of(20L, 30L));

        manager.rejectCall(room.getCallId(), 20);

        assertEquals(CallRoom.CallStatus.RINGING, room.getStatus());
        assertEquals(CallRoom.ParticipantStatus.DECLINED, room.getParticipantStatus(20));
        assertTrue(room.isInvited(30));
        assertNotNull(manager.getCall(room.getCallId()));
    }

    @Test
    void disconnectingDirectCallParticipantCleansUpRoom() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createCall(10, 20, CallRoom.CallType.AUDIO);

        manager.removeUserFromAllCalls(20);

        assertEquals(CallRoom.CallStatus.ENDED, room.getStatus());
        assertNull(manager.getCall(room.getCallId()));
    }

    @Test
    void creatorLeavingAGroupCallDoesNotEndItForTheOthers() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createGroupCall(10, 99, CallRoom.CallType.VIDEO, Set.of(20L, 30L));
        manager.join(room.getCallId(), 20);
        assertEquals(Set.of(10L, 20L), manager.join(room.getCallId(), 30).peers());

        assertFalse(manager.leave(room.getCallId(), 10).ended());
        assertFalse(manager.isUserBusy(10));
        assertFalse(manager.leave(room.getCallId(), 20).ended());
        assertTrue(manager.leave(room.getCallId(), 30).ended());
        assertNull(manager.getCall(room.getCallId()));
    }

    @Test
    void groupCallEndsWhenEveryInviteeDeclines() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createGroupCall(10, 99, CallRoom.CallType.AUDIO, Set.of(20L, 30L));
        assertFalse(manager.decline(room.getCallId(), 20).ended());
        CallManager.Outcome last = manager.decline(room.getCallId(), 30);
        assertTrue(last.ended());
        assertEquals(Set.of(10L), last.recipients());
        assertFalse(manager.isUserBusy(10));
    }

    @Test
    void cancellingAGroupCallBeforeAnyAnswerFreesEveryInvitee() {
        CallManager manager = new CallManager();
        CallRoom room = manager.createGroupCall(10, 99, CallRoom.CallType.AUDIO, Set.of(20L, 30L));
        CallManager.Outcome outcome = manager.leave(room.getCallId(), 10);
        assertTrue(outcome.ended());
        assertEquals(Set.of(20L, 30L), outcome.recipients());
        assertFalse(manager.isUserBusy(20));
    }
}
