package fukaisystem.application.business;

import java.io.IOException;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.Vector;

import javax.servlet.ServletResponse;

import org.apache.log4j.Logger;

import fukaisystem.dto.business.OrderDocumentDTO;
import fukaisystem.foundation.ServiceFoundation;
import fukaisystem.util.ArrivalNotifier;

/**
 * 注文データを登録する
 *
 * 入荷年月日が新たに入力された部品は、部品入荷確認アプリ(FugaTracker)へ
 * 入荷として通知する。通知はコミット後に行う({@link #access} を参照)。
 * 通知するのは対象の大分類の行だけである({@link ArrivalNotifier#isTargetCategory})。
 *
 * <p>
 * 新たに入荷となった行には入荷イベントIDを振り、在庫明細に保持する。FugaTracker は
 * これで工場モニタの重複受信を排除する。明細のIDは登録のたびに行の並び順で振り直すため、
 * 入荷の識別には使えない。登録し直しても、以前から入荷済だった行は入荷イベントIDを引き継ぐ
 * ({@link #findArrivals} を参照)。
 *
 * <p>
 * 入荷済の明細がある注文は削除しない(注文期と注文番号を 0 にした登録)。削除すると入荷の
 * 記録が消え、FugaTracker の部品表でも未入荷に戻ってしまう。
 *
 * <p>
 * 注文番号と伝票番号は {@code MAX()+1} でアプリ側が採番する。既定の READ COMMITTED では
 * 最大値を読むために取った共有ロックが読み終えた時点で解放されるため、
 * 同時に登録すると同じ番号を採ってしまう。これを防ぐため、採番のために読む T_在庫_親 には
 * {@code WITH (UPDLOCK, HOLDLOCK)} を指定し、登録し終えるまでロックを保持する。
 *
 * <p>
 * 既存の注文を扱う場合は、入荷済の行を集める前に対象の在庫親IDをロックし、
 * 集めてから明細を入れ直し終えるまで別の登録が割り込まないようにする。
 * 割り込まれると入荷通知の差分がずれ、鳴るはずのチャイムが鳴らない・
 * 鳴らないはずのチャイムが鳴るといったことが起きる。
 *
 * <p>
 * 〆後の納品書日を弾く判定でも T_指定納品書 をロックする。判定と登録の間に
 * {@link fukaisystem.application.aggregate.SetClose} で〆られると、〆後のデータが登録できてしまう。
 *
 * <p>
 * 〆済みの納品書が付いた登録済みの行は、そのまま残す。〆済みの納品書・〆た月の納品書日を
 * 新しく付けた行は、納品書を外して登録し、警告を返す。〆の前に読み込んだ画面からの登録
 * (画面が〆済みとして送ってきた行が DB と合わない)は、何も登録せずにエラーを返す。
 */
public class OrderRegister extends ServiceFoundation {

	protected static final Logger logger = Logger.getLogger("A1");

	/*
	 * 明細行(Vector)の列位置
	 *
	 * 並びは T_在庫_子 の列順に合わせてあり、納品書まわりの 5 項目がその後ろに続く。
	 * 0:表示CD 1:大分類CD 2:中分類CD 3:小分類CD 4:材料品名 5:各FLG 6:数量 7:数量単位CD
	 * 8:重量長さ 9:単価 10:金額 11:図面番号 12:部品番号 13:備考 14:入庫年月日 15:入庫場所
	 * 16:入荷チェック 17:納品書番号 18:納品書日 19:消費税 20:納品書チェック 21:〆FLG
	 *
	 * 図面番号・部品番号の追加で位置が動いたため、以降の項目は定数で参照する。
	 * 画面側(OrderSelectedInfoPanel)の列順と必ず一致させること。
	 */

	/** 納品書番号の列位置 */
	private static final int SLIP_NO_INDEX = 17;

	/** 納品書日の列位置 */
	private static final int SLIP_DATE_INDEX = 18;

	/** 消費税の列位置 */
	private static final int SLIP_TAX_INDEX = 19;

	/** 納品書チェックの列位置 */
	private static final int SLIP_CHECKED_INDEX = 20;

	/** 〆FLGの列位置 */
	private static final int SLIP_CLOSED_INDEX = 21;

	/** 〆の前に読み込んだ画面から登録しようとしたときのエラー */
	static final String STALE_CLOSED_SLIP_ERROR = "読み込んだ後に納品書が〆られたため登録できません\n注文を読み直してから登録してください";

	/**
	 * 今回の登録で新たに入荷となった部品。コミット後に通知する
	 *
	 * サーブレットは単一のインスタンスを全リクエストで共有するため、
	 * 同時に登録が行われても混ざらないようスレッドごとに保持する。
	 */
	private final ThreadLocal<List<ArrivalNotifier.Arrival>> arrivals = new ThreadLocal<List<ArrivalNotifier.Arrival>>();

	/**
	 * コミットが完了してから入荷を通知する
	 *
	 * {@link ServiceFoundation#access} は transaction() が null を返すとロールバックする。
	 * transaction() の中で通知してしまうと、ロールバックされた入荷でも
	 * 工場モニタのチャイムが鳴ってしまうため、ここで通知する。
	 */
	@Override
	protected Object access(Connection c, ServletResponse response, Object obj) throws Exception {
		arrivals.set(new ArrayList<ArrivalNotifier.Arrival>());
		try {
			Object result = super.access(c, response, obj);
			if (result != null) {
				ArrivalNotifier.notifyArrivals(
					getServletContext().getInitParameter(ArrivalNotifier.URL_PARAMETER),
					arrivals.get()
				);
			}
			return result;
		} finally {
			// リクエストのスレッドは使い回されるため必ず片付ける
			arrivals.remove();
		}
	}

	@Override
	public Object transaction(Connection c, ServletResponse response, Object o) throws IOException, SQLException {

		OrderDocumentDTO odd = cast(response, o, OrderDocumentDTO.class);
		int orderID = odd.orderID();
		Map<Integer, DeliverySlip> taxMap = null;
		// 登録前に入荷済だった行の入荷イベントID(部品を表すキーごと)。新規登録の場合は空のまま
		Map<String, LinkedList<String>> previousArrivals = new HashMap<String, LinkedList<String>>();
		// この注文そのものを更新・削除する登録か(新規や、別の注文として登録し直す場合は false)
		boolean isSameOrder = orderID != 0 && (odd.orderSlipNum() != 0 || odd.orderNum1() + odd.orderNum2() == 0);
		// 登録前からこの注文に付いていた〆済みの納品書の行数(納品書番号ごと)
		Map<Integer, Integer> registeredClosedSlips = new HashMap<Integer, Integer>();
		if (orderID != 0) {
			// 入荷済・〆済みの行を集めてから明細を入れ直し終えるまで、この注文への割り込みを防ぐ。
			// 納品書(T_指定納品書)より先にロックする(親テーブルから順にロックする決まり)
			lock(c, "T_在庫_親", "在庫親ID=?", orderID);
			// 明細を入れ直す前に、どの部品が既に入荷済だったかを控えておく
			// (入荷通知の差分判定と、入荷イベントIDの引き継ぎ用)
			previousArrivals = findArrivals(c, orderID);
			if (isSameOrder) {
				registeredClosedSlips = findClosedSlips(c, orderID);
			}
		}

		boolean isParentEditable = true; // 納品書番号が入ったデータが１つでもあるか
		taxMap = new HashMap<Integer, DeliverySlip>(); // 指定納品書のデータ
		List<Vector<Object>> regVector = new ArrayList<Vector<Object>>();
		// 画面から〆済みの行として届き、そのまま残す行の数(納品書番号ごと)
		Map<Integer, Integer> keptClosedSlips = new HashMap<Integer, Integer>();
		// 〆後の納品書のため、納品書を付けずに登録した行の番号(1 始まり。画面の行番号と同じ)
		List<Integer> closedSlipRows = new ArrayList<Integer>();
		int rowNumber = 0;
		for (Vector<Object> record : odd.getDataVector()) {
			rowNumber++;
			if (
				record.get(SLIP_NO_INDEX) == null || record.get(SLIP_DATE_INDEX) == null
					|| !(Boolean)record.get(SLIP_CHECKED_INDEX)
			) { // 納品書番号か納品日がnullまたは納品書チェックなし
				// 納品書入力をクリアし、登録用データに追加
				clearSlip(record);
				regVector.add(record);
				continue;
			}
			int slipNo = (Integer)record.get(SLIP_NO_INDEX);
			DeliverySlip closedSlip = findClosedSlip(c, slipNo);
			if (closedSlip != null) {
				if (isSameOrder && (Boolean)record.get(SLIP_CLOSED_INDEX)) {
					// 登録済みの〆後の行は、そのまま残す(画面でも編集・削除させていない)
					// 1行でも指定納品書が〆られていたら親データの編集を不可に
					isParentEditable = false;
					// 〆後なので変更されてはいないはずだが念のため登録データをセットしておく
					record.set(SLIP_DATE_INDEX, closedSlip.getDate());
					record.set(SLIP_TAX_INDEX, closedSlip.getTax());
					record.set(SLIP_CHECKED_INDEX, true);
					record.set(SLIP_CLOSED_INDEX, true);
					regVector.add(record);
					keptClosedSlips.merge(slipNo, 1, Integer::sum);
				} else {
					// 〆済みの納品書を新しく付けた(付け替えた)行。〆済みの納品書は変えられないので、
					// 納品書日が〆ていない月でも、納品書を外して登録する
					clearSlip(record);
					regVector.add(record);
					closedSlipRows.add(rowNumber);
				}
			} else if (isClosedMonth(c, (java.util.Date)record.get(SLIP_DATE_INDEX))) {
				// 納品書日が〆た月に入る納品書を新しく付けた行。納品書を外して登録する
				clearSlip(record);
				regVector.add(record);
				closedSlipRows.add(rowNumber);
			} else {
				// データはそのまま使用
				regVector.add(record);
				// 納品書番号、納品書日、消費税、〆FLGをMapにセット（後でT_指定納品書にmergeするため）
				if (!taxMap.containsKey(slipNo) || !(Boolean)record.get(SLIP_CLOSED_INDEX)) {
					// 納品書番号が同じデータ又は〆後データは省く
					taxMap.put(
						slipNo,
						new DeliverySlip(
							new Date(((java.util.Date)record.get(SLIP_DATE_INDEX)).getTime()),
							record.get(SLIP_TAX_INDEX) == null ? 0 : (Integer)record.get(SLIP_TAX_INDEX)
						)
					);
				}
			}
		}
		if (!keptClosedSlips.equals(registeredClosedSlips)) {
			// 画面が〆済みとして送ってきた行が、DB の〆済みの行と合わない。画面を読み込んだ後に〆られた
			// (またはほかで注文が変更された)古い画面である。このまま登録すると、〆済みの行が新しく付けた行と
			// みなされて納品書が外れ、変更や削除もそのまま通ってしまうため、何も登録しない
			addError(STALE_CLOSED_SLIP_ERROR);
			return null; // 何も変えずにロールバックし、エラーを返す
		}
		if (!closedSlipRows.isEmpty()) {
			// 〆後の納品書は登録できないが、行そのものは納品書を付けずに登録する。
			// 登録は止めないので、エラーではなく警告として知らせる
			addWarning(
				joinRowNumbers(closedSlipRows) + "行目は納品書日が〆後か、納品書№が〆済みのため、納品書を付けずに登録しました"
			);
		}
		if (odd.orderNum1() + odd.orderNum2() == 0) {
			// 注文期と注文番号を0に変更したということは、消去せよということ
			if (!previousArrivals.isEmpty()) {
				// 入荷済の明細がある注文は削除しない。入荷の記録が消え、部品表でも未入荷に戻ってしまうため
				addError(DeleteData.ARRIVED_ORDER_ERROR);
				return null; // 何も変えずにロールバックし、エラーを返す
			}
			if (isParentEditable) {
				// 削除
				if (orderID != 0) {
					try (PreparedStatement ps = c.prepareStatement("DELETE FROM T_在庫_親 WHERE 在庫親ID=?");) {
						ps.setInt(1, orderID);
						ps.executeUpdate();
					}
					try (PreparedStatement ps = c.prepareStatement("DELETE FROM T_在庫_子 WHERE 在庫親ID=?");) {
						ps.setInt(1, orderID);
						ps.executeUpdate();
						orderID = 0;
					}
				}
			}
		} else {
			int orderNum = odd.orderNum2();
			// 在庫用注文番号（≠注文書番号）自動採番
			if (orderNum == 0) {
				try (
					PreparedStatement ps = c.prepareStatement(
						"SELECT CASE WHEN MAX(注文番号) IS NULL THEN 1 ELSE MAX(注文番号)+1 END AS 新注文番号"
							+ " FROM T_在庫_親 WITH (UPDLOCK, HOLDLOCK) WHERE 注文期=? AND 注文番号<9999"
					);
				) {
					ps.setInt(1, odd.orderNum1()); // 注文期
					try (ResultSet rs = ps.executeQuery();) {
						if (rs.next()) {
							orderNum = rs.getInt("新注文番号");
						}
					}
				}
			}

			if (orderID == 0 || odd.orderSlipNum() == 0) { // ID又は注文書番号が0 → 新規

				try (
					PreparedStatement ps = c.prepareStatement(
						"INSERT INTO T_在庫_親" +
							" OUTPUT inserted.在庫親ID as newId, inserted.更新日" +
							" SELECT ?, ?, ?, MAX(伝票番号)+1, ?, ?, ?, ?, ?, ?, ? FROM T_在庫_親 WITH (UPDLOCK, HOLDLOCK)"
					);
				) {
					int i = 1;
					ps.setInt(i++, odd.orderNum1()); // 注文期
					ps.setInt(i++, orderNum); // 注文番号
					ps.setString(i++, odd.orderNum3()); // 注文枝番
					// 自動採番
					// ps.setInt(i++, odd.getInt(3)); //伝票番号
					ps.setInt(i++, odd.accountID()); // 仕入先CD
					ps.setDate(i++, odd.publishDate()); // 注文年月日
					ps.setDate(i++, odd.dueDate()); // 指定納期
					ps.setString(i++, odd.note1()); // 摘要
					ps.setString(i++, odd.note2()); // 納入先指定
					ps.setTimestamp(i++, new Timestamp(new java.util.Date().getTime())); // 更新日
					ps.setInt(i++, 0); // 更新者CD
					boolean isResultSet = ps.execute();
					int updateCount = 0;
					while (true) {
						if (isResultSet) {
							try (ResultSet rs = ps.getResultSet();) {
								while (rs.next()) {
									orderID = rs.getInt(1);
								}
							}
						} else {
							updateCount = ps.getUpdateCount();
							if (updateCount == -1) {
								break;
							}
						}
						isResultSet = ps.getMoreResults();
					}
				}

			} else {
				// 更新
				if (isParentEditable) {
					try (
						PreparedStatement ps = c.prepareStatement(
							"UPDATE T_在庫_親 SET"
								+ " 注文期=?, 注文番号=?, 注文枝番=?, 仕入先CD=?, 注文年月日=?, 指定納期=?,"
								+ " 摘要=?, 納入先指定=?, 更新日=?, 更新者CD=?"
								+ " WHERE 在庫親ID=?"
						);
					) {
						int i = 1;
						ps.setInt(i++, odd.orderNum1()); // 注文期
						ps.setInt(i++, orderNum); // 注文番号
						ps.setString(i++, odd.orderNum3()); // 注文枝番
						// 自動採番
						// ps.setInt(i++, odd.getInt(3)); //伝票番号
						ps.setInt(i++, odd.accountID()); // 仕入先CD
						ps.setDate(i++, odd.publishDate()); // 注文年月日
						ps.setDate(i++, odd.dueDate()); // 指定納期
						ps.setString(i++, odd.note1()); // 摘要
						ps.setString(i++, odd.note2()); // 納入先指定
						ps.setTimestamp(i++, new Timestamp(new java.util.Date().getTime())); // 更新日
						ps.setInt(i++, 0); // 更新者CD
						ps.setInt(i++, orderID); // 在庫親ID
						ps.executeUpdate();
					}
				}
				// 子孫のデータ更新は、削除→追加にて
				// 〆後に〆前の画面から登録しようとした場合は、納品書の判定(STALE_CLOSED_SLIP_ERROR)でエラーにしてある
				try (PreparedStatement ps = c.prepareStatement("DELETE FROM T_在庫_子 WHERE 在庫親ID=?");) {
					// where以降
					ps.setInt(1, orderID); // 在庫親ID
					ps.executeUpdate();
				}
			}

			int k = 1;
			try (
				PreparedStatement ps = c.prepareStatement(
					"INSERT INTO T_在庫_子 ("
						+ "在庫親ID, ID, 表示CD, 大分類CD, 中分類CD, 小分類CD, 材料品名, 各FLG,"
						+ " 数量, 数量単位CD, 重量長さ, 単価, 金額, 図面番号, 部品番号,"
						+ " 備考, 入庫年月日, 入庫場所, 納品書番号, 入荷イベントID"
						+ ") VALUES("
						+ "?, ?, ?, ?, ?, ?, ?, ?, ?, ?,"
						+ "?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
				);
			) {
				for (Vector<Object> record : regVector) {
					int tag = (Integer)record.get(0);
					if (tag != 0) {
						int i = 1;
						int j = 0;
						ps.setInt(i++, orderID); // 親ID
						ps.setInt(i++, k); // ID
						ps.setInt(i++, (Integer)record.get(j++)); // 表示CD
						int coarseCode = (record.get(j) == null) ? 0 : (Integer)record.get(j);
						ps.setInt(i++, coarseCode);
						j++; // 大分類CD
						ps.setInt(i++, (record.get(j) == null) ? 0 : (Integer)record.get(j));
						j++; // 中分類CD
						ps.setInt(i++, (record.get(j) == null) ? 0 : (Integer)record.get(j));
						j++; // 小分類CD
						String partName = (String)record.get(j++); // 名称
						ps.setString(i++, partName);
						ps.setBoolean(i++, (Boolean)record.get(j++)); // 各FLG
						int quantity = (Integer)record.get(j++); // 数量
						ps.setInt(i++, quantity);
						ps.setInt(i++, (Integer)record.get(j++)); // 数量単位CD
						ps.setDouble(i++, (Double)record.get(j++)); // 重量長さ（単位を要検討のこと）
						ps.setInt(i++, (Integer)record.get(j++)); // 単価
						ps.setInt(i++, (Integer)record.get(j++)); // 金額
						String drawingNo = (String)record.get(j++);
						if (drawingNo != null && drawingNo.trim().isEmpty()) {
							drawingNo = null; // 未入力は空文字ではなく NULL で持つ
						}
						ps.setString(i++, drawingNo); // 図面番号
						Integer partNo = (Integer)record.get(j++);
						if (partNo == null) {
							ps.setNull(i++, java.sql.Types.SMALLINT); // 部品番号
						} else {
							ps.setInt(i++, partNo);
						}
						ps.setString(i++, (String)record.get(j++)); // 備考
						java.util.Date arrivedDate = (java.util.Date)record.get(j++);
						ps.setDate(i++, arrivedDate == null ? null : new java.sql.Date(arrivedDate.getTime()));
						String location = (String)record.get(j);
						if (location != null && location.trim().isEmpty()) {
							location = null; // 未入力は空文字ではなく NULL で持つ
						}
						ps.setString(i++, location); // 入庫場所
						j += 2; // 入庫場所（チェックボックスを飛ばすためj+=2）
						ps.setInt(i++, record.get(j) == null ? 0 : (Integer)record.get(j)); // 納品書番号

						// 入荷イベントID。登録前から入荷済だった行(同じキー)が残っていれば 1 件取り出して
						// 引き継ぎ、残っていなければ今回新たに入荷となった行として新しく振る。
						// 取り出した分は一覧から除くため、同じキーの行が複数あっても正しく数えられる
						String arrivalEventId = null; // 入荷していない行は NULL
						boolean isNewArrival = false;
						if (arrivedDate != null) {
							LinkedList<String> previous = previousArrivals
								.get(arrivalKey(drawingNo, partNo, partName, quantity));
							isNewArrival = previous == null || previous.isEmpty();
							arrivalEventId = isNewArrival ? UUID.randomUUID().toString() : previous.removeFirst();
						}
						ps.setString(i, arrivalEventId); // 入荷イベントID
						ps.addBatch();

						// 入荷イベントID は入荷した行すべてに振るが、工場へ通知するのは対象の大分類の行だけ
						if (isNewArrival && ArrivalNotifier.isTargetCategory(coarseCode)) {
							String supplier = odd.accountName();
							if (supplier == null || supplier.trim().isEmpty()) {
								// 仕入先名は工場のモニタに表示されるため、欠けたままでは通知しない
								logger.warn("仕入先名が取得できないため入荷を通知しません: " + partName);
							} else {
								arrivals.get().add(
									new ArrivalNotifier.Arrival(
										orderID,
										k,
										arrivalEventId,
										productionNo(odd.orderNum1(), orderNum, odd.orderNum3()),
										supplier,
										partName,
										drawingNo,
										partNo,
										location
									)
								);
							}
						}
						k++;
					}
				}
				int[] updateCounts = ps.executeBatch();
				logger.info("T_在庫_子は" + updateCounts.length + "件処理されました。");
			}

			try (
				PreparedStatement ps = c.prepareStatement(
					"MERGE INTO T_指定納品書 WITH (HOLDLOCK) AS t"
						+ " USING (SELECT ? AS ID, ? AS 納品書日, ? AS 消費税) AS w"
						+ "  ON t.ID=w.ID AND t.〆FLG='false'"
						+ " WHEN MATCHED THEN"
						+ "  UPDATE SET"
						+ "   t.ID = w.ID,"
						+ "   t.納品書日 = w.納品書日,"
						+ "   t.消費税 = w.消費税"
						+ " WHEN NOT MATCHED THEN"
						+ "  INSERT VALUES(w.ID, w.納品書日, w.消費税, 'false');"
				);
			) {
				for (Map.Entry<Integer, DeliverySlip> e : taxMap.entrySet()) {
					ps.setInt(1, e.getKey()); // ID
					ps.setDate(2, e.getValue().getDate());
					ps.setInt(3, e.getValue().getTax()); // 消費税
					ps.addBatch();
				}
				int[] updateCounts = ps.executeBatch();
				logger.info("T_指定納品書は" + updateCounts.length + "件処理されました。");
			}

			// 注文書データで使用していない納品書番号は削除する。
			// 〆済みの納品書は、どの経路で参照が無くなっても消さない(〆た後の集計が変わってしまうため)
			try (
				PreparedStatement ps = c.prepareStatement(
					"delete from T_指定納品書 where ISNULL(〆FLG, 'false')='false' AND ID IN ("
						+ "select ID from T_指定納品書 f WHERE NOT EXISTS("
						+ "SELECT 1 FROM T_在庫_子 c WHERE c.納品書番号=f.ID))"
				);
			) {
				ps.executeUpdate();
			}
		}
		return orderID;
	}

	/**
	 * 登録前に入荷済だった行の入荷イベントIDを、部品を表すキーごとに集める
	 *
	 * 注文登録は明細を全行 DELETE してから INSERT し直すため、入庫年月日が
	 * 入っているというだけでは、今回入荷したのか以前から入荷済だったのかを
	 * 区別できない。登録前の状態と突き合わせるためにここで控えておく。
	 *
	 * 同じキーの行は複数ありうるので、キーごとに明細IDの順で一覧に持つ。登録する行は
	 * 同じキーの一覧から 1 件ずつ取り出し、取り出せた行は以前からの入荷として入荷イベントIDを
	 * 引き継ぐ。取り出しきった後の行が新たな入荷になる。
	 *
	 * @param c Connectionオブジェクト
	 * @param orderID 在庫親ID
	 *
	 * @return 部品を表すキーごとの、入庫年月日が入っていた行の入荷イベントIDの一覧
	 * @throws SQLException
	 */
	private Map<String, LinkedList<String>> findArrivals(Connection c, int orderID) throws SQLException {
		Map<String, LinkedList<String>> previousArrivals = new HashMap<String, LinkedList<String>>();
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT 図面番号, 部品番号, 材料品名, 数量, 入荷イベントID FROM T_在庫_子"
					+ " WHERE 在庫親ID=? AND 入庫年月日 IS NOT NULL ORDER BY ID"
			);
		) {
			ps.setInt(1, orderID);
			try (ResultSet rs = ps.executeQuery();) {
				while (rs.next()) {
					int partNoValue = rs.getInt("部品番号");
					Integer partNo = rs.wasNull() ? null : Integer.valueOf(partNoValue);
					String key = arrivalKey(
						rs.getString("図面番号"), partNo, rs.getString("材料品名"), rs.getInt("数量")
					);
					LinkedList<String> arrivalEventIds = previousArrivals.get(key);
					if (arrivalEventIds == null) {
						arrivalEventIds = new LinkedList<String>();
						previousArrivals.put(key, arrivalEventIds);
					}
					arrivalEventIds.add(rs.getString("入荷イベントID"));
				}
			}
		}
		return previousArrivals;
	}

	/**
	 * 注文に付いている〆済みの納品書を、納品書番号ごとの行数で集める
	 *
	 * 画面が〆済みとして送ってきた行の数と比べ、〆の前に読み込んだ古い画面からの登録を見分けるのに使う。
	 * 集めてから登録し終えるまでに〆られないよう、注文に付いている納品書は〆の有無によらずロックする。
	 *
	 * @param c Connectionオブジェクト
	 * @param orderID 在庫親ID
	 *
	 * @return 納品書番号ごとの、〆済みの納品書が付いている行の数
	 * @throws SQLException
	 */
	private Map<Integer, Integer> findClosedSlips(Connection c, int orderID) throws SQLException {
		Map<Integer, Integer> closedSlips = new HashMap<Integer, Integer>();
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT c.納品書番号, s.〆FLG FROM T_在庫_子 c"
					+ " INNER JOIN T_指定納品書 s WITH (UPDLOCK, HOLDLOCK) ON s.ID=c.納品書番号"
					+ " WHERE c.在庫親ID=?"
			);
		) {
			ps.setInt(1, orderID);
			try (ResultSet rs = ps.executeQuery();) {
				while (rs.next()) {
					if (rs.getBoolean("〆FLG")) {
						closedSlips.merge(rs.getInt("納品書番号"), 1, Integer::sum);
					}
				}
			}
		}
		return closedSlips;
	}

	/**
	 * 〆済みの納品書を取得する
	 *
	 * 判定から登録までの間に〆られないよう、納品書の行は〆の有無によらずロックする。
	 *
	 * @param c Connectionオブジェクト
	 * @param slipNo 納品書番号
	 *
	 * @return 〆済みであれば、その納品書日と消費税。納品書が無いか〆ていなければ null
	 * @throws SQLException
	 */
	private DeliverySlip findClosedSlip(Connection c, int slipNo) throws SQLException {
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT 納品書日, 消費税, 〆FLG FROM T_指定納品書 WITH (UPDLOCK, HOLDLOCK) WHERE ID=?"
			);
		) {
			ps.setInt(1, slipNo);
			try (ResultSet rs = ps.executeQuery();) {
				if (rs.next() && rs.getBoolean("〆FLG")) {
					return new DeliverySlip(rs.getDate("納品書日"), rs.getInt("消費税"));
				}
			}
		}
		return null;
	}

	/**
	 * 納品書日が〆た月に入るかを判定する
	 *
	 * 〆を記録する表が無いため、その月に〆済みの納品書が 1 件でもあれば〆た月とみなす。
	 * 納品書の無い月を〆るときは印の納品書が入る(fukaisystem.application.aggregate.SetClose)ので、
	 * 〆た月には必ず〆済みの納品書がある。
	 * 判定から登録までの間に〆られないよう、その月の〆済みの納品書をロックする。
	 *
	 * @param c Connectionオブジェクト
	 * @param slipDate 納品書日
	 *
	 * @return 〆た月に入れば {@code true}
	 * @throws SQLException
	 */
	private boolean isClosedMonth(Connection c, java.util.Date slipDate) throws SQLException {
		try (
			PreparedStatement ps = c.prepareStatement(
				"SELECT ID FROM T_指定納品書 WITH (UPDLOCK, HOLDLOCK)"
					+ " WHERE 納品書日>=? and 納品書日<? and 〆FLG='true'"
			);
		) {
			Calendar cal = Calendar.getInstance();
			cal.setTime(slipDate);
			cal.set(Calendar.DATE, 1); // その月の１日
			ps.setDate(1, new Date(cal.getTimeInMillis()));
			cal.add(Calendar.MONTH, 1); // 翌月１日
			ps.setDate(2, new Date(cal.getTimeInMillis()));
			boolean isClosed = false;
			try (ResultSet rs = ps.executeQuery();) {
				while (rs.next()) { // 該当する行をすべてロックするため最後まで読む
					isClosed = true;
				}
			}
			return isClosed;
		}
	}

	/**
	 * 行から納品書を外す(納品書番号・納品書日・消費税・納品書チェック)
	 *
	 * @param record 明細行
	 */
	private static void clearSlip(Vector<Object> record) {
		record.set(SLIP_NO_INDEX, 0);
		record.set(SLIP_DATE_INDEX, null);
		record.set(SLIP_TAX_INDEX, 0);
		record.set(SLIP_CHECKED_INDEX, false);
	}

	/**
	 * 入荷判定用のキーを組み立てる
	 *
	 * 図面番号と部品番号が揃っていればその組で部品が一意に定まるため、これをキーにする。
	 * 品名は同じものが複数の図面に現れるうえ、数量を直しただけで別の行と見なされ、
	 * 入荷済の行を編集しただけで再通知になってしまうため使わない。
	 *
	 * 部品に紐付かない材料の行は図面番号・部品番号を持たないので、
	 * 従来どおり品名と数量の組で数える。
	 *
	 * @param drawingNo 図面番号(部品に紐付かない行では null)
	 * @param partNo 部品番号(同上)
	 * @param partName 品名
	 * @param quantity 数量
	 *
	 * @return 入荷判定用のキー
	 */
	private String arrivalKey(String drawingNo, Integer partNo, String partName, int quantity) {
		// 区切りには品名・図面番号に現れない文字を使い、別の組と衝突しないようにする
		if (drawingNo != null && !drawingNo.trim().isEmpty() && partNo != null) {
			return "P" + " " + drawingNo + " " + partNo;
		}
		return "M" + " " + partName + " " + quantity;
	}

	/**
	 * 製番(製作期-製作番号 製作枝番)を組み立てる
	 *
	 * 在庫の注文期・注文番号・注文枝番は製作期・製作番号・製作枝番と対応しており、
	 * 集計処理でもこの組み合わせで結合している。
	 *
	 * 枝番は番号との間に半角スペースを空ける。枝番が無い場合はスペースも付けない。
	 * 部品入荷確認アプリ(FugaTracker)の fukaisystem.repository.Arrivals#productionNo と
	 * 同じ規則にすること。ずれると同じ入荷が入荷通知と入荷一覧で違う製番に見える。
	 *
	 * @param orderNum1 注文期
	 * @param orderNum2 注文番号
	 * @param orderNum3 注文枝番
	 *
	 * @return 製番の文字列(例: 72-2003、枝番ありなら 72-2003 A)
	 */
	private String productionNo(int orderNum1, int orderNum2, String orderNum3) {
		String branchNo = orderNum3 == null ? "" : orderNum3.trim();
		return orderNum1 + "-" + orderNum2 + (branchNo.isEmpty() ? "" : " " + branchNo);
	}

	/**
	 * 行番号を「1、3、5」の形に並べる(注文画面のメッセージと同じ書き方)
	 *
	 * @param rows 行番号(1 始まり)
	 *
	 * @return 読点で区切った行番号
	 */
	private static String joinRowNumbers(List<Integer> rows) {
		StringBuilder sb = new StringBuilder();
		for (Integer row : rows) {
			if (sb.length() > 0) {
				sb.append("、");
			}
			sb.append(row);
		}
		return sb.toString();
	}

	private class DeliverySlip {
		Date date;
		int tax;

		DeliverySlip(Date date, int tax) {
			this.date = date;
			this.tax = tax;
		}

		Date getDate() {
			return date;
		}

		int getTax() {
			return tax;
		}
	}
}
