package cn.tolim.pudans.contract.creation;

import java.time.Instant;

public record GenerationErrorNote(
        String errorCode, String note, String updatedBy, Instant updatedAt) {

    public GenerationErrorNote {
        if (errorCode == null || errorCode.isBlank()) {
            throw new IllegalArgumentException("errorCode must not be blank");
        }
        if (errorCode.length() > 128) {
            throw new IllegalArgumentException("errorCode must not exceed 128 characters");
        }
        if (note == null || note.isBlank()) {
            throw new IllegalArgumentException("note must not be blank");
        }
        if (updatedBy == null || updatedBy.isBlank()) {
            throw new IllegalArgumentException("updatedBy must not be blank");
        }
        if (updatedAt == null) {
            throw new IllegalArgumentException("updatedAt must not be null");
        }
    }
}
