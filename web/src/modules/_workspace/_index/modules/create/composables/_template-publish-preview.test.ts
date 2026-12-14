import assert from "node:assert/strict";
import test from "node:test";

const previewModule = import(new URL("./_template-publish-preview.ts", import.meta.url).href) as Promise<
    typeof import("./_template-publish-preview")
>;

test("prefers an image thumbnail even when the source is a video", async () => {
    const { resolveTemplatePublishPreview } = await previewModule;

    assert.deepEqual(
        resolveTemplatePublishPreview({
            mediaType: "video",
            previewVideoUrl: "/preview/video.mp4",
            thumbnailUrl: "/preview/cover.jpg",
        }),
        { kind: "image", src: "/preview/cover.jpg" },
    );
});

test("uses the real video address when a video source has no thumbnail", async () => {
    const { resolveTemplatePublishPreview } = await previewModule;

    assert.deepEqual(
        resolveTemplatePublishPreview({
            mediaType: "VIDEO",
            previewVideoUrl: " /preview/video.mp4 ",
        }),
        { kind: "video", src: "/preview/video.mp4" },
    );
});

test("falls back when a non-video source has no thumbnail", async () => {
    const { resolveTemplatePublishPreview } = await previewModule;

    assert.equal(
        resolveTemplatePublishPreview({
            mediaType: "image",
            previewVideoUrl: "/preview/video.mp4",
        }),
        null,
    );
});

test("falls back when a video source has no real address", async () => {
    const { resolveTemplatePublishPreview } = await previewModule;

    assert.equal(resolveTemplatePublishPreview({ mediaType: "video" }), null);
    assert.equal(resolveTemplatePublishPreview({ mediaType: "video", previewVideoUrl: "  " }), null);
});
