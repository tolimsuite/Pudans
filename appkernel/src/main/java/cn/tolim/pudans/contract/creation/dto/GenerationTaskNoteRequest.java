package cn.tolim.pudans.contract.creation.dto;

import io.swagger.v3.oas.annotations.media.Schema;

public record GenerationTaskNoteRequest(
        String note,
        @Schema(defaultValue = "false", description = "Apply the note to every failed task with the same error code.")
                Boolean applyToSameError) {

    public GenerationTaskNoteRequest {
        if (applyToSameError == null) {
            applyToSameError = false;
        }
    }
}
