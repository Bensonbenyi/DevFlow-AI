/** 解析授权仓库版本。 */
package io.devflow.git;
import io.devflow.domain.Command;

import reactor.core.publisher.Mono;

public interface RepositorySource {
    /** 将已授权的分支固定为完整提交号。 */
    Mono<String> resolve(Command input);
}
