package com.whatsapp.model;

import java.util.Set;

/** A zero id creates a conversation. Existing members are reconciled under a row lock. */
public record GroupEdit(long conversationId, String name, String description, String avatar,
                        Set<Long> members, Set<Long> originalMembers) { }
