package io.github.iamr0s.carvex.carplay

import io.github.iamr0s.carvex.sessioncore.MainAudioOwnership
import io.github.iamr0s.carvex.carplay.core.ScreenResourceModes

/** Wire entity 1 is Phone; entity 2 is ACC. receiverDeclared expects ACC ownership. */
internal fun MainAudioOwnership.receiverDeclaredModes(state:ScreenResourceModes.State) {
    // 借用期间约束 requestUI/拿回的是 unborrowConstraint，与 mcarplay 的仲裁口径一致。
    val terms=state.audioTerms
    receiverDeclared(state.audioOwner==2,if(state.audioBorrowed)terms.unborrow else terms.take)
}
