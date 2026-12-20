
package com.whatsapp.ui;

/**
 * États visibles de l'écran Appels.
 *
 * CONNECTED n'est atteint que lorsque WebRTC confirme PeerState.CONNECTED.
 * ENDED et FAILED sont des états terminaux : l'appel est déjà libéré côté
 * client, la carte de fin reste affichée quelques secondes puis l'écran
 * retourne à IDLE.
 */
public enum CallState {

    /** Aucun appel : le hall (liste de contacts) est affiché. */
    IDLE,

    /** START_CALL envoyé, réponse du serveur (callId) pas encore reçue. */
    OUTGOING_STARTING,

    /** Le serveur a notifié le destinataire : sonnerie côté appelé. */
    OUTGOING_RINGING,

    /** INCOMING_CALL reçu : l'utilisateur doit accepter ou refuser. */
    INCOMING_RINGING,

    /** Appel accepté, négociation WebRTC en cours (pas encore connecté). */
    CONNECTING,

    /** WebRTC a confirmé la connexion (PeerState.CONNECTED). */
    CONNECTED,

    /** Connexion média temporairement perdue (PeerState.DISCONNECTED). */
    RECONNECTING,

    /** Appel terminé normalement (raccroché, refusé, manqué...). */
    ENDED,

    /** Appel interrompu par une erreur (média, réseau, serveur). */
    FAILED;

    /** Vrai tant qu'un appel est réellement en cours ou en préparation. */
    public boolean isActive() {
        return this != IDLE && this != ENDED && this != FAILED;
    }

    /** Vrai pour les cartes de fin (ENDED / FAILED). */
    public boolean isTerminal() {
        return this == ENDED || this == FAILED;
    }

    /** Vrai si la sonnerie visuelle (halos) doit être animée. */
    public boolean isRinging() {
        return this == OUTGOING_STARTING
                || this == OUTGOING_RINGING
                || this == INCOMING_RINGING;
    }

    /** Vrai si la couche média WebRTC est (ou doit être) démarrée. */
    public boolean hasMedia() {
        return this == CONNECTING || this == CONNECTED || this == RECONNECTING;
    }
}

