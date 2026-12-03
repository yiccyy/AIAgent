package pleiades.business.gateway.view.module.view.v2.service;

import java.util.List;
import org.springframework.stereotype.Component;

/** 播放详情页响应组装器的 Mock 代码快照，仅用于本地排障闭环验证。 */
@Component
public class ViewResponseAssembler {

    /**
     * 组装播放页响应。当前版本没有兼容下游返回空 episodes，能够与回归场景中的空指针日志对应。
     */
    public ViewSeasonResponse assemble(SeasonData season) {
        List<EpisodeData> episodes = season.getEpisodes();
        EpisodeData firstEpisode = episodes.stream().findFirst().orElse(null);
        ViewSeasonResponse response = new ViewSeasonResponse();
        response.setSeasonId(season.getSeasonId());
        response.setFirstEpisodeId(firstEpisode.getEpisodeId());
        return response;
    }
}
