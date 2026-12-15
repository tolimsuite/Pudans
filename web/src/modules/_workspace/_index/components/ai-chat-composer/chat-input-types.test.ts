import assert from "node:assert/strict";
import test from "node:test";

const chatInputTypes = import(new URL("./chat-input-types.ts", import.meta.url).href) as Promise<
    typeof import("./chat-input-types")
>;

test("skill capsules preserve the registered skill id", async () => {
    const { capsuleFromSkill } = await chatInputTypes;
    const capsule = capsuleFromSkill({
        id: "skill-alias",
        kind: "skill",
        label: "示例技能",
        skillId: "table",
    });

    assert.deepEqual(capsule, {
        id: "table",
        kind: "skill",
        label: "示例技能",
        skillId: "table",
    });
});

test("image and document shortcuts keep their kind without a skill id", async () => {
    const { capsuleFromSkill } = await chatInputTypes;
    const image = capsuleFromSkill({ id: "image", kind: "image", label: "图片生成" });
    const document = capsuleFromSkill({ id: "document", kind: "document", label: "云文档" });

    assert.deepEqual(image, {
        id: "image",
        kind: "image",
        label: "图片生成",
        skillId: undefined,
    });
    assert.deepEqual(document, {
        id: "document",
        kind: "document",
        label: "云文档",
        skillId: undefined,
    });
});

test("skill keys and kinds always produce non-empty ids and labels", async () => {
    const { capsuleFromSkill } = await chatInputTypes;

    for (const key of ["table", "writing", "weekly", "translate", "ppt", "meeting"]) {
        const capsule = capsuleFromSkill({
            id: key,
            kind: "skill",
            label: "示例技能",
            skillId: key,
        });

        assert.ok(capsule.id.trim().length > 0);
        assert.ok(capsule.label.trim().length > 0);
        assert.equal(capsule.kind, "skill");
        assert.equal(capsule.skillId, key);
    }
});
