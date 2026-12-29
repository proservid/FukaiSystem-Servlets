package fukaisystem.application.attendance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import javax.servlet.ServletResponse;

import fukaisystem.domain.attendance.TimeRecord;
import fukaisystem.dto.attendance.RecordHistoryDTO;
import fukaisystem.foundation.ServiceFoundation;

/**
 * 日次打刻データの編集履歴を返す
 *
 * <p>
 * 版 0 は T_打刻、版 k は k 回目の「修正を反映」後の状態。
 * {@link WriteModify} は 1 回の登録で全行に同じ日時を入れるため、
 * T_打刻修正 の修正日時が変わるごとに 1 版とする。
 * 修正行は全項目方式のため、該当者の値を丸ごと置き換えて次の版を作る。
 */
public class ReadHistory extends ServiceFoundation {

	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {

		LocalDate date = cast(response, o, LocalDate.class);
		if (date == null) {
			return null;
		}

		// 版ごとの行の並びを揃えるため人員CD順に保持する
		Map<Integer, TimeRecord.Builder> builders = new TreeMap<>();
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT * FROM T_打刻 WHERE 年月日=? AND 削除日時 IS NULL"
			);
		) {
			ps.setObject(1, date);
			ResultSet rs = ps.executeQuery();
			while (rs.next()) {
				builders.put(rs.getInt("人員CD"), ReadRecords.fromRecord(rs));
			}
		}

		List<List<TimeRecord>> versions = new ArrayList<>();
		List<LocalDateTime> modifiedDates = new ArrayList<>();
		versions.add(build(builders));
		modifiedDates.add(null); // 版 0 は CSV

		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT * FROM T_打刻修正 WHERE 年月日=? AND 削除日時 IS NULL ORDER BY 修正日時, 人員CD, 修正ID"
			);
		) {
			ps.setObject(1, date);
			ResultSet rs = ps.executeQuery();
			LocalDateTime current = null;
			while (rs.next()) {
				LocalDateTime modified = rs.getObject("修正日時", LocalDateTime.class);
				if (current != null && !current.equals(modified)) {
					// 修正日時が変わったら、ここまでの修正を 1 版として確定する
					versions.add(build(builders));
					modifiedDates.add(current);
				}
				current = modified;

				int memberCD = rs.getInt("人員CD");
				TimeRecord.Builder builder = builders.get(memberCD);
				if (builder == null) {
					// 打刻データがなく修正のみの場合 (出張など)
					builder = TimeRecord.builder().employeeNo(memberCD);
					builders.put(memberCD, builder);
				}
				ReadRecords.applyModify(builder, rs);
			}
			if (current != null) {
				versions.add(build(builders));
				modifiedDates.add(current);
			}
		}

		return new RecordHistoryDTO(versions, modifiedDates);
	}

	/**
	 * その時点の全員分の打刻データを作成する
	 *
	 * @param builders 人員CDをキーとするビルダー
	 * @return 人員CD順の打刻データ
	 */
	private static List<TimeRecord> build(Map<Integer, TimeRecord.Builder> builders) {
		List<TimeRecord> records = new ArrayList<>();
		for (TimeRecord.Builder builder : builders.values()) {
			records.add(builder.build());
		}
		return records;
	}
}
