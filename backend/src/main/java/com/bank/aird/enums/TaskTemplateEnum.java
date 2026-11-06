package com.bank.aird.enums;

/**
 * 任务模板 ID 枚举（AI 自动判断前后端类型，计划会可改）。
 */
public enum TaskTemplateEnum {
    DEFAULT(0, "默认模板"),
    FRONTEND_BACKEND(2997240, "前端+后端"),
    FRONTEND_ONLY(3008364, "仅前端"),
    BACKEND_ONLY(3008363, "仅后端");

    private final int id;
    private final String label;

    TaskTemplateEnum(int id, String label) {
        this.id = id;
        this.label = label;
    }

    public int getId() {
        return id;
    }

    public String getLabel() {
        return label;
    }

    public static boolean isValid(Integer id) {
        if (id == null) {
            return true;
        }
        for (TaskTemplateEnum e : values()) {
            if (e.id == id) {
                return true;
            }
        }
        return false;
    }

    /** Mock AI 判定：按故事内容关键词推断前后端类型。 */
    public static int judgeByContent(String text) {
        if (text == null) {
            return DEFAULT.id;
        }
        boolean front = text.contains("页面") || text.contains("界面") || text.contains("前端") || text.contains("展示");
        boolean back = text.contains("接口") || text.contains("服务") || text.contains("后端") || text.contains("数据");
        if (front && back) {
            return FRONTEND_BACKEND.id;
        }
        if (front) {
            return FRONTEND_ONLY.id;
        }
        if (back) {
            return BACKEND_ONLY.id;
        }
        return DEFAULT.id;
    }
}
