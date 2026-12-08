package com.kai.assistant.voice.turn

/**
 * Voice turn state machine:
 * IDLE → LISTENING → THINKING → SPEAKING → INTERRUPTING → LISTENING|IDLE
 *
 * Pure logic — unit-testable without Android.
 */
enum class TurnState {
    IDLE,
    LISTENING,
    THINKING,
    SPEAKING,
    INTERRUPTING,
}

enum class TurnEvent {
    START_LISTEN,
    SPEECH_FINAL,
    THINK_DONE,
    SPEAK_START,
    SPEAK_END,
    BARGE_IN,
    INTERRUPT_DONE,
    CANCEL,
    ERROR,
}

data class TurnTransition(
    val from: TurnState,
    val event: TurnEvent,
    val to: TurnState,
    val accepted: Boolean,
)

class VoiceTurnMachine(
    initial: TurnState = TurnState.IDLE,
) {
    var state: TurnState = initial
        private set

    fun reset() {
        state = TurnState.IDLE
    }

    fun offer(event: TurnEvent): TurnTransition {
        val from = state
        val to = next(from, event)
        val accepted = to != null
        if (accepted) state = to!!
        return TurnTransition(from, event, if (accepted) to!! else from, accepted)
    }

    companion object {
        fun next(from: TurnState, event: TurnEvent): TurnState? = when (event) {
            TurnEvent.CANCEL, TurnEvent.ERROR -> TurnState.IDLE
            TurnEvent.START_LISTEN -> when (from) {
                TurnState.IDLE, TurnState.SPEAKING, TurnState.INTERRUPTING, TurnState.THINKING ->
                    TurnState.LISTENING
                TurnState.LISTENING -> TurnState.LISTENING
            }
            TurnEvent.SPEECH_FINAL -> when (from) {
                TurnState.LISTENING, TurnState.INTERRUPTING -> TurnState.THINKING
                else -> null
            }
            TurnEvent.THINK_DONE -> when (from) {
                TurnState.THINKING -> TurnState.SPEAKING
                else -> null
            }
            TurnEvent.SPEAK_START -> when (from) {
                TurnState.THINKING, TurnState.IDLE -> TurnState.SPEAKING
                TurnState.SPEAKING -> TurnState.SPEAKING
                else -> null
            }
            TurnEvent.SPEAK_END -> when (from) {
                TurnState.SPEAKING -> TurnState.IDLE
                TurnState.INTERRUPTING -> TurnState.LISTENING
                else -> null
            }
            TurnEvent.BARGE_IN -> when (from) {
                TurnState.SPEAKING -> TurnState.INTERRUPTING
                else -> null
            }
            TurnEvent.INTERRUPT_DONE -> when (from) {
                TurnState.INTERRUPTING -> TurnState.LISTENING
                else -> null
            }
        }

        fun isBusy(state: TurnState): Boolean = state != TurnState.IDLE
    }
}
