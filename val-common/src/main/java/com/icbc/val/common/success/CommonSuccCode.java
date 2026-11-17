package com.icbc.val.common.success;

/**
 * 通用成功状态码
 */
public enum CommonSuccCode implements ISuccessCode{
    RANDOM_SUCCESS("生成随机数成功"),
    SESSION_SUCCESS("会话未超时"),
    OP_COMMON_LANG("语言切换成功"),
    COMMON_SUCCESS("success"),
    QUERY_PAGE_SUCCESS("分页查询成功");

    private String desc;

    CommonSuccCode(String desc) {
        this.desc = desc;
    }

    @Override
    public String getDesc() {
        return this.desc;
    }

}
