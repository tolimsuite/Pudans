package cn.tolim.pudans.core.creation.content;

import cn.tolim.pudans.contract.creation.GenerationTask;
import cn.tolim.pudans.contract.creation.Template;

public final class TemplateAttribution {

    private TemplateAttribution() {}

    // 模板媒体类型必须与生成任务的媒体类型一致。
    public static boolean mediaMatches(Template template, String mediaType) {
        return template.mediaType().equals(mediaType);
    }

    // 图片模板按是否带输入在文本与编辑间切换，视频文生模板带输入时使用参考模式。
    public static boolean operationMatches(Template template, String operation, boolean hasInputs) {
        var templateOperation = template.operation();
        if (templateOperation.equals(operation)) {
            return true;
        }
        if (GenerationTask.MediaType.IMAGE.getCode().equals(template.mediaType())) {
            return (GenerationTask.Operation.TEXT.getCode().equals(operation)
                            || GenerationTask.Operation.EDIT.getCode().equals(operation))
                    && ("text".equals(templateOperation) || "edit".equals(templateOperation));
        }
        return hasInputs
                && "text".equals(templateOperation)
                && GenerationTask.Operation.REFERENCE.getCode().equals(operation);
    }
}
