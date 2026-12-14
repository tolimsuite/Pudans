package cn.tolim.pudans.contract.creation;

import java.time.Instant;
import java.util.UUID;

public record GenerationTaskNote(UUID taskId, String note, String updatedBy, Instant updatedAt) {

    public GenerationTaskNote {
        if (taskId == null) {
            throw new IllegalArgumentException("taskId must not be null");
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
