package pleiades.business.gateway.view.module.view.v2.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/** 播放详情页聚合服务的 Mock 代码快照，仅用于本地排障闭环验证。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ViewSeasonV2Service {

    private static final String RELEASE_VERSION = "2026.07.14-rc3";

    private final SeasonQueryService seasonQueryService;
    private final ViewResponseAssembler responseAssembler;

    /**
     * 执行步骤：1、记录请求入口；2、查询剧集数据；3、组装播放详情页响应。
     */
    public ViewSeasonResponse query(ViewSeasonRequest request) {
        log.info("view request received, color={}, ep_id={}", request.getColor(), request.getEpId());
        SeasonData season = seasonQueryService.query(request.getSeasonId());
        try {
            return responseAssembler.assemble(season);
        } catch (NullPointerException exception) {
            log.error("baseline view assembler failed after release, error=NullPointerException, version={}",
                RELEASE_VERSION, exception);
            throw exception;
        }
    }
}
