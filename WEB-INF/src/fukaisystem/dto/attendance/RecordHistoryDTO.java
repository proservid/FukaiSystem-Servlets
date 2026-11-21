package fukaisystem.dto.attendance;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

import fukaisystem.domain.attendance.TimeRecord;

/**
 * 1 日分の打刻の編集履歴
 *
 * <p>版 0 は CSV 取り込み結果（T_打刻）、版 k（k ≥ 1）は k 回目の「修正を反映」後の状態。
 * 1 回の登録で同じ登録日時が入る T_打刻修正 の行をまとめて 1 版とする。
 */
public class RecordHistoryDTO implements Serializable {

	private static final long serialVersionUID = 1L;

	/** 版ごとの全員分の打刻（インデックス＝版番号） */
	List<List<TimeRecord>> versions;
	/** 版ごとの修正日時（インデックス＝版番号。版 0 は CSV のため null） */
	List<LocalDateTime> modifiedDates;

	public RecordHistoryDTO(List<List<TimeRecord>> versions, List<LocalDateTime> modifiedDates) {
		this.versions = versions;
		this.modifiedDates = modifiedDates;
	}

	public List<List<TimeRecord>> getVersions() {
		return versions;
	}

	public List<LocalDateTime> getModifiedDates() {
		return modifiedDates;
	}

	/**
	 * 最終版の版番号を返す
	 *
	 * @return 最終版の版番号（修正がなければ 0）
	 */
	public int getLatestVersion() {
		return versions.size() - 1;
	}
}
