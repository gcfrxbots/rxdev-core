package com.keepebble.core.foodvisor

import java.util.UUID

/**
 * Shared AppMessage protocol between the Foodvisor Pebble watchapp and RxDev Core.
 * Must match foodvisor-app/src/c/protocol.h exactly.
 */
object FoodvisorProtocol {
    val WATCHAPP_UUID: UUID = UUID.fromString("f00d1504-7a3b-4c9e-8d12-5e4a9b7c3007")
    const val FOODVISOR_PACKAGE: String = "io.foodvisor.foodvisor"

    // AppMessage Keys (uint32)
    const val KEY_MSG_TYPE: UInt = 1u
    const val KEY_REMAINING_KCAL: UInt = 2u   // Int32 (negative = over budget)
    const val KEY_GOAL_KCAL: UInt = 3u        // UInt16 (0 if unknown)
    const val KEY_EATEN_KCAL: UInt = 4u       // UInt16 (0 if unknown)
    const val KEY_BURNED_KCAL: UInt = 5u      // UInt16 (0 if unknown)
    const val KEY_UPDATED_MIN_AGO: UInt = 6u  // UInt16 (0xFFFF if never)
    const val KEY_STATUS_FLAGS: UInt = 7u     // UInt8
    const val KEY_STATUS_TEXT: UInt = 8u      // Text (max 40 UTF-8 bytes)

    // Watch -> Phone opcodes
    const val MSG_W2P_INIT: UByte = 1u
    const val MSG_W2P_REFRESH: UByte = 2u

    // Phone -> Watch opcodes
    const val MSG_P2W_CALORIES: UByte = 10u

    // Status bit flags
    const val FLAG_HAS_DATA: Int = 1
    const val FLAG_IS_TODAY: Int = 2
    const val FLAG_SOURCE_WIDGET: Int = 4
    const val FLAG_SOURCE_JOURNAL: Int = 8

    const val UPDATED_NEVER: Int = 0xFFFF
    const val MAX_STATUS_TEXT_BYTES: Int = 40
}
