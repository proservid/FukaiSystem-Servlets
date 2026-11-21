package fukaisystem.application.attendance;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.ServletResponse;

import fukaisystem.domain.attendance.DailyRecords;
import fukaisystem.domain.attendance.TimeRecord;
import fukaisystem.foundation.ServiceFoundation;

/**
 * 日次打刻データを返す
 */
public class ReadRecords extends ServiceFoundation {

	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {

		LocalDate date = cast(response, o, LocalDate.class);
		if (date == null) {
			return null;
		}

		Map<Integer, TimeRecord.Builder> builders = new HashMap<>();
		LocalDateTime registerDate = null;
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT * FROM T_打刻 WHERE 年月日=? AND 削除日時 IS NULL"
			);
		) {
			ps.setObject(1, date);
			ResultSet rs = ps.executeQuery();
			while (rs.next()) {
				registerDate = rs.getObject("登録日時", LocalDateTime.class);
				TimeRecord.Builder builder = TimeRecord.builder()
					.employeeNo(rs.getInt("人員CD"))
					.timeCardNo(rs.getInt("カード番号"))
					.clockIn(rs.getObject("出勤時刻", LocalTime.class))
					.goOut(rs.getObject("外出時刻", LocalTime.class))
					.returnIn(rs.getObject("戻り時刻", LocalTime.class))
					.clockOut(rs.getObject("退勤時刻", LocalTime.class))
					.note(rs.getString("備考"));
				builders.put(rs.getInt("人員CD"), builder);
			}
		}
		// T_打刻修正 の 1 行は修正後の全項目の状態を表す（全項目方式）。
		// 修正ID の昇順に読み、各行の全項目で上書きすることで最新の修正行が残る。
		// 時刻の NULL は「未修正」ではなく「時刻なし（クリア）」を意味する。
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT * FROM T_打刻修正 WHERE 年月日=? AND 削除日時 IS NULL ORDER BY 人員CD, 修正ID"
			);
		) {
			ps.setObject(1, date);
			ResultSet rs = ps.executeQuery();
			while (rs.next()) {
				int memberCD = rs.getInt("人員CD");
				TimeRecord.Builder builder = builders.get(memberCD);
				if (builder == null) {
					// 打刻データがなく修正のみの場合 (出張など)
					builder = TimeRecord.builder().employeeNo(memberCD);
					builders.put(memberCD, builder);
				}
				builder
					.clockIn(rs.getObject("出勤時刻", LocalTime.class))
					.goOut(rs.getObject("外出時刻", LocalTime.class))
					.returnIn(rs.getObject("戻り時刻", LocalTime.class))
					.clockOut(rs.getObject("退勤時刻", LocalTime.class))
					.businessTrip(rs.getBoolean("出張FLG"))
					.amPaidHoliday(rs.getBoolean("前休FLG"))
					.pmPaidHoliday(rs.getBoolean("後休FLG"))
					.paidHoliday(rs.getBoolean("有給FLG"))
					.compDay(rs.getBoolean("代休FLG"))
					.note(rs.getString("備考"));
			}
		}
		List<TimeRecord> records = new ArrayList<>();
		for (Map.Entry<Integer, TimeRecord.Builder> m : builders.entrySet()) {
			records.add(m.getValue().build());
		}

		boolean isHoliday = false;
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT 1 FROM T_祝日 WHERE 祝日=?"
			);
		) {
			ps.setObject(1, date);
			ResultSet rs = ps.executeQuery();
			if (rs.next()) {
				isHoliday = true;
			}
		}

		return DailyRecords.builder()
			.workDate(date)
			.records(records)
			.holiday(isHoliday)
			.registerDate(registerDate)
			.build();
	}
}
