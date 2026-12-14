export type TemplatePublishPreview = {
    kind: "image" | "video";
    src: string;
};

export type TemplatePublishPreviewInput = {
    mediaType?: string | null;
    previewVideoUrl?: string | null;
    thumbnailUrl?: string | null;
};

export function resolveTemplatePublishPreview(input: TemplatePublishPreviewInput): TemplatePublishPreview | null {
    const thumbnailUrl = input.thumbnailUrl?.trim();

    if (thumbnailUrl) {
        return { kind: "image", src: thumbnailUrl };
    }

    if (input.mediaType?.trim().toLowerCase() !== "video") {
        return null;
    }

    const previewVideoUrl = input.previewVideoUrl?.trim();

    return previewVideoUrl ? { kind: "video", src: previewVideoUrl } : null;
}
