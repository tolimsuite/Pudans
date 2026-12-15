import assert from "node:assert/strict";
import test from "node:test";

const conversationUtils = import(new URL("./conversation-utils.ts", import.meta.url).href) as Promise<
    typeof import("./conversation-utils")
>;

test("document attachments always support preview", async () => {
    const { attachmentSupportsPreview } = await conversationUtils;

    assert.equal(attachmentSupportsPreview({ kind: "document", name: "unknown.bin" }), true);
});

test("previewable file extensions and MIME types support preview", async () => {
    const { attachmentSupportsPreview } = await conversationUtils;

    for (const name of ["notes.md", "readme.txt", "manual.pdf", "report.docx", "sheet.xlsx", "data.csv"]) {
        assert.equal(attachmentSupportsPreview({ name }), true);
    }
    assert.equal(attachmentSupportsPreview({ contentType: "text/markdown", name: "document" }), true);
});

test("media and unsupported attachments keep their existing interactions", async () => {
    const { attachmentSupportsPreview } = await conversationUtils;

    for (const asset of [
        { contentType: "image/png", kind: "image", name: "image.png" },
        { contentType: "audio/mpeg", kind: "audio", name: "audio.mp3" },
        { contentType: "video/mp4", kind: "video", name: "video.mp4" },
        { contentType: "application/zip", kind: "other", name: "archive.zip" },
    ]) {
        assert.equal(attachmentSupportsPreview(asset), false);
    }
    assert.equal(attachmentSupportsPreview(undefined), false);
});
