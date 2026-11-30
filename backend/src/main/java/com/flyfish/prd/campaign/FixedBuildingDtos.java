package com.flyfish.prd.campaign;

/**
 * 固定物建筑的请求 / 响应对象（D162，契约 §132）。
 *
 * <p>两个端点都在战役下：放入 = 建卡 + 拉卡（一步完成），移除 = 把该卡在**本战役**里置停用。
 * 卡本身保留在店家名下（项目约定 2：不物理删除）。
 */
public final class FixedBuildingDtos {

    private FixedBuildingDtos() {
    }

    /**
     * 放入一个固定物建筑：只要一个名字就能建（性别 / 种族 / 立绘全部可选，缺省走兜底）。
     *
     * <p>为什么不复用 NPC 建卡请求：NPC 建卡的性别与种族是**必填**（默认立绘按「种族 × 性别」挑），
     * 而固定物建筑是场景物件，逼店家先建种族没有意义。这里缺省 = 性别 U、种族空（走兜底立绘）。
     */
    public record PlaceFixedBuildingRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String characterName,
            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,
            @jakarta.validation.constraints.Size(max = 2000) String background) {
    }
}
