package fukaisystem.application.aggregate;

import java.io.IOException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.Calendar;

import javax.servlet.ServletResponse;

import fukaisystem.foundation.ServiceFoundation;

/**
 * 指定した年月を〆る
 *
 * その期間の指定納品書の〆FLG を立てる。〆た月の指定納品書は、注文の登録で新しく付けることも
 * 変えることもできなくなる(OrderRegister)。
 *
 * <p>
 * 期間に指定納品書が 1 件も無いときは、〆たことを残すため、印の指定納品書
 * (ID は -yyyyMM、納品書日はその月の 1 日、消費税 0、〆済み)を入れる。注文の登録は
 * その月に〆済みの指定納品書があるかで〆た月かを判定するため、印が無いと、納品書の無いまま
 * 〆た月を見分けられない。印は注文明細から参照されないので、集計の金額は変わらない。
 * 〆を解除すると印は消す({@link SetRelease})。
 *
 * @author kameura
 *
 */
public class SetClose extends ServiceFoundation {

	/**
	 * 〆たことを残す印の指定納品書の ID を組み立てる
	 *
	 * 実在の納品書№は 10 以上なので、負の ID とはぶつからない。
	 *
	 * @param year 年
	 * @param month 月
	 *
	 * @return -yyyyMM の形の ID(例: 2026 年 9 月なら -202609)
	 */
	static int closeMarkId(int year, int month) {
		return -(year * 100 + month);
	}

	/**
	 * 〆の更新と印の追加を 1 つのトランザクションで行うため、transaction を上書きする
	 */
	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {

		Date from = cast(response, o, Date.class);
		Calendar target = Calendar.getInstance();
		target.setTime(from); // 今月1日
		int year = target.get(Calendar.YEAR);
		int month = target.get(Calendar.MONTH) + 1;
		target.add(Calendar.MONTH, 1); // 翌月1日
		Date to = new Date(target.getTimeInMillis());
		target.setTime(from); // 今月1日（次の2014年判定のためにこのタイミングでセットする必要がある）

		Date from2 = null;
		Date to2 = null;

		if (target.get(Calendar.YEAR) < 2014) { // 2013年以前は25日〆
			if (target.get(Calendar.MONTH) == 11) { // 12月は11月26日から12月31日
				to2 = to;
				target.add(Calendar.DATE, 25); // 今月26日
				target.add(Calendar.MONTH, -1); // 先月26日
				from2 = new Date(target.getTimeInMillis());
			} else {
				target.add(Calendar.DATE, 25); // 今月26日
				to2 = new Date(target.getTimeInMillis());
				if (target.get(Calendar.MONTH) == 0) { // 1月は1月1日から1月25日
					from2 = from;
				} else {
					target.add(Calendar.MONTH, -1); // 先月26日
					from2 = new Date(target.getTimeInMillis());
				}
			}
		} else { // 2014年以後は月末〆
			to2 = to;
			from2 = from;
		}

		String sql = "UPDATE T_指定納品書"
			+ " SET 〆FLG = 'true'"
			+ " WHERE 納品書日>=? and 納品書日<?";
		int closedCount;
		try (PreparedStatement ps = c.prepareStatement(sql);) {
			int n = 1;
			ps.setDate(n++, month == 1 ? from : from2); // 納品
			ps.setDate(n++, month == 12 ? to : to2); // 納品
			closedCount = ps.executeUpdate();
		}
		if (closedCount == 0) {
			// 納品書の無い月。〆たことを残すため、印の指定納品書を入れる。
			// 同じ月をもう一度〆たときは、印が上の UPDATE の対象になるので増えない
			try (
				PreparedStatement ps = c.prepareStatement(
					"INSERT INTO T_指定納品書 (ID, 納品書日, 消費税, 〆FLG) VALUES (?, ?, 0, 'true')"
				);
			) {
				ps.setInt(1, closeMarkId(year, month));
				ps.setDate(2, from); // 今月1日(2013年以前の25日〆の期間にも入る)
				ps.executeUpdate();
			}
		}
		return true;
	}
}