package fukaisystem.dto.attendance;

import java.io.Serializable;

/**
 * 「修正を反映」の登録要求（打刻修正と、それを反映した日次集計）
 *
 * <p>両方を 1 リクエスト・1 トランザクションで登録し、修正だけ登録されて
 * 日次集計が古いまま残る状態を防ぐ。
 */
public class RegisterModifyDTO implements Serializable {

	private static final long serialVersionUID = 1L;

	ModifiedDTO modified;
	WorkDailiesDTO workDailies;

	public RegisterModifyDTO(ModifiedDTO modified, WorkDailiesDTO workDailies) {
		this.modified = modified;
		this.workDailies = workDailies;
	}

	public ModifiedDTO getModified() {
		return modified;
	}

	public WorkDailiesDTO getWorkDailies() {
		return workDailies;
	}
}
